import React, { useState, useRef, useEffect } from 'react';
import {
  Input,
  Button,
  Avatar,
  List,
  Space,
  Typography,
  Tooltip,
  Modal,
  Spin,
} from 'antd';
import {
  SendOutlined,
  UserOutlined,
  ClearOutlined,
  ExpandOutlined,
  CustomerServiceOutlined,
  LeftOutlined,
  RightOutlined,
  MenuOutlined,
  CloseOutlined,
  LoadingOutlined,
  CheckCircleOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { streamChat, chatWithLangGraph } from '../api/chat';
import { getCurrentTime } from '../api/time';
import { getContextualAction, inferIntentAction } from '../utils/chatToolActions';
import { ACTIVE_SESSION_KEY } from '../utils/chatSessionStorage';
import AssistantAvatar from '../components/AssistantAvatar';
import ChatGuidePanel from '../components/ChatGuidePanel';
import ToolResultCard from '../components/ToolResultCard';
import MarkdownContent from '../components/MarkdownContent';
import styles from '../components/ChatBot.module.css';
import pageStyles from './AIServicePage.module.css';
import useTypewriter from '../hooks/useTypewriter';
import { useDocumentTitle } from '../hooks/useDocumentTitle';

const { Text } = Typography;

interface Message {
  id: string;
  role: 'user' | 'assistant' | 'system';
  content: string;
  timestamp: Date;
  type?: 'text' | 'flight' | 'order' | 'action';
  metadata?: Record<string, unknown>;
  streaming?: boolean;
  tool_calls?: Array<{ tool: string; name?: string; status?: string; agent?: string; label?: string; data?: unknown }>;
  intent?: string;
  agent?: string;
  toolEvents?: Array<{
    type: 'tool_start' | 'tool_end';
    tool: string;
    status?: string;
    duration_ms?: number;
    output?: unknown;
    args?: Record<string, unknown>;
  }>;
  ragSources?: { sources: string; chunk_count: number };
}

const intentLabelMap: Record<string, string> = {
  // DEFECT D-08: the backend LangGraph agent emits `greeting` (and can emit
  // other intents); unmapped values leaked through getIntentLabel() and were
  // rendered verbatim as a raw identifier ("greeting") above the reply bubble.
  greeting: 'chatBot.intentGreeting',
  flight_search: 'chatBot.intentFlightSearch',
  booking: 'chatBot.intentBooking',
  support: 'chatBot.intentSupport',
  travel_planner: 'chatBot.intentTravelPlanner',
  member_concierge: 'chatBot.intentMemberConcierge',
  general: 'chatBot.intentGeneral',
  operations_monitor: 'chatBot.intentOperationsMonitor',
  rag: 'chatBot.intentRag',
};

const toolNameMap: Record<string, string> = {
  search_flights: 'chatBot.toolSearchFlights',
  get_my_orders: 'chatBot.toolGetMyOrders',
  get_order_detail: 'chatBot.toolGetOrderDetail',
  refund_order: 'chatBot.toolRefundOrder',
  change_order: 'chatBot.toolChangeOrder',
  get_queue_status: 'chatBot.toolGetQueueStatus',
  get_member_info: 'chatBot.toolGetMemberInfo',
  get_flight_info: 'chatBot.toolGetFlightInfo',
  get_flight_status: 'chatBot.toolGetFlightStatus',
};

function getIntentLabel(t: (key: string) => string, intent?: string): string {
  if (!intent) return t('chatBot.intentGeneral');
  const key = intentLabelMap[intent];
  // Never surface a raw identifier to the user: fall back to the generic label
  // when the backend introduces an intent this build does not know about.
  return key ? t(key) : t('chatBot.intentGeneral');
}

function getToolLabel(t: (key: string) => string, tool?: string): string {
  if (!tool) return t('chatBot.toolDefault');
  return t(toolNameMap[tool] || tool);
}

function formatTime(date: Date): string {
  return date.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' });
}

function shouldRenderMessage(msg: Message): boolean {
  if (msg.role !== 'assistant') return true;
  if (msg.streaming) return true;
  const hasContent = typeof msg.content === 'string' && msg.content.trim().length > 0;
  const hasExtras =
    (msg.toolEvents?.length ?? 0) > 0 ||
    (msg.tool_calls?.length ?? 0) > 0 ||
    (msg.ragSources?.chunk_count ?? 0) > 0;
  return hasContent || hasExtras;
}

const AIServicePage: React.FC = () => {
  const { t } = useTranslation();
  useDocumentTitle('ai.pageTitle', '智能客服 - FlyBook');
  const navigate = useNavigate();
  const [sessionId] = useState<string>(() => {
    const existing = localStorage.getItem(ACTIVE_SESSION_KEY);
    if (existing) return existing;
    const newId = crypto.randomUUID();
    localStorage.setItem(ACTIVE_SESSION_KEY, newId);
    return newId;
  });
  const [messages, setMessages] = useState<Message[]>([
    {
      id: '0',
      role: 'assistant',
      content: t('ai.welcomeMessage'),
      timestamp: new Date(),
      type: 'text',
    },
  ]);
  const [input, setInput] = useState('');
  const [loading, setLoading] = useState(false);
  const [isStreaming, setIsStreaming] = useState(false);
  const [expanded, setExpanded] = useState(false);
  const [baseDate, setBaseDate] = useState<Date>(new Date());
  const [sidebarCollapsed, setSidebarCollapsed] = useState(false);
  const [mobileHelperOpen, setMobileHelperOpen] = useState(false);
  const [guideVisible, setGuideVisible] = useState(true);
  // 消息区自身的滚动容器。用 scrollTop 而不是 scrollIntoView：
  // 后者会连带把整个文档滚下去，卡片一旦锁成视口高度，顶部导航就会被顶出屏幕。
  const messagesRef = useRef<HTMLDivElement>(null);
  const isSendingRef = useRef(false);
  const streamingAssistantIdRef = useRef<string | null>(null);
  // 安全兜底定时器：流结束后 120s 打字机仍未完成则强制 flush
  // 35ms/字快速打字机下 1500 字回复需 ~53s，120s 足够自然清空
  const safetyTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const lastTickRef = useRef<{ time: number; len: number }>({ time: 0, len: 0 });
  const renderFallbackRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const lastAssistantIdRef = useRef<string | null>(null);

  // 打字机 Hook：通过 onTick 回调直接更新 DOM，绕过 React 8 automatic batching。
  // React 18 即使使用 flushSync 也会在调度层批量化多次 setState，导致逐字
  // onTick 被合并为 100ms+ 一次的批量 DOM 更新（视觉上"一段一段"）。
  // 这里直接通过 querySelector 定位 streaming content span 并设置 textContent，
  // 完全绕过 React 渲染管线，确保每次 1 字增长立即反映到 DOM。
  // 同时调用 setMessages 异步同步状态（会话切换/刷新后内容完整），允许 React 自由 batch。
  const typewriter = useTypewriter({
    onTick: (text: string) => {
      const now = Date.now();
      const last = lastTickRef.current;
      // 节流：距上次更新 ≥100ms 或文本长度差 ≥5 字符
      const shouldUpdate = (now - last.time >= 100) || (text.length - last.len >= 5);
      if (!shouldUpdate) return;
      lastTickRef.current = { time: now, len: text.length };
      // 流式期间用 streamingAssistantIdRef，流结束后用 lastAssistantIdRef
      const id = streamingAssistantIdRef.current || lastAssistantIdRef.current;
      if (!id) return;
      setMessages((prev) => prev.map((m) =>
        m.id === id ? { ...m, content: text } : m
      ));
    },
  });

  // 打字机完成监听：当 isTyping 从 true→false 时，收尾消息状态。
  // hook 内部通过 streamFinishedRef 管理完成状态，此处无需额外条件。
  useEffect(() => {
    if (!typewriter.isTyping) {
      // 打字机完成：确保 streaming 已设为 false（onDone 可能已设置，这里兜底）
      const id = streamingAssistantIdRef.current || lastAssistantIdRef.current;
      if (id) {
        setMessages((prev) => prev.map((m) =>
          m.id === id ? { ...m, streaming: false } : m
        ));
        streamingAssistantIdRef.current = null;
      }
      if (safetyTimerRef.current !== null) {
        clearTimeout(safetyTimerRef.current);
        safetyTimerRef.current = null;
      }
      if (renderFallbackRef.current !== null) {
        clearTimeout(renderFallbackRef.current);
        renderFallbackRef.current = null;
      }
    }
  }, [typewriter.isTyping]);

  // 组件卸载时清理安全定时器并 flush 打字机，避免更新已卸载组件
  useEffect(() => {
    return () => {
      if (safetyTimerRef.current !== null) {
        clearTimeout(safetyTimerRef.current);
        safetyTimerRef.current = null;
      }
      if (renderFallbackRef.current !== null) {
        clearTimeout(renderFallbackRef.current);
        renderFallbackRef.current = null;
      }
      typewriter.flush();
    };
    // typewriter.flush 是稳定的 useCallback，safetyTimerRef 是稳定的 ref，无需依赖
  }, []);

  useEffect(() => {
    let active = true;
    getCurrentTime()
      .then((date) => {
        if (active) setBaseDate(date);
      })
      .catch(() => {
        if (active) setBaseDate(new Date());
      });
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    const el = messagesRef.current;
    if (!el) return;
    el.scrollTo({ top: el.scrollHeight, behavior: 'smooth' });
  }, [messages]);

  const handleSend = async (text?: string) => {
    const messageText = text || input.trim();
    if (!messageText || isSendingRef.current || loading) return;

    isSendingRef.current = true;
    // 上一条回复仍在打字时先 flush 补全：done 后输入框即解锁，若此时发送
    // 新消息，reset() 会丢弃 buffer 中未显示的字符，旧回复将永久截断。
    // isTyping 为 false 时 buffer 已清空，跳过 flush（避免空 onTick 抹掉旧内容）。
    if (typewriter.isTyping) {
      // 重置节流基准，确保 flush 的最后一次 onTick 不被节流拦截
      lastTickRef.current = { time: 0, len: 0 };
      typewriter.flush();
    }
    typewriter.reset();
    if (safetyTimerRef.current !== null) {
      clearTimeout(safetyTimerRef.current);
      safetyTimerRef.current = null;
    }
    // 清除旧的降级定时器
    if (renderFallbackRef.current !== null) {
      clearTimeout(renderFallbackRef.current);
      renderFallbackRef.current = null;
    }

    const userMsg: Message = {
      id: Date.now().toString(),
      role: 'user',
      content: messageText,
      timestamp: new Date(),
      type: 'text',
    };

    const assistantId = (Date.now() + 1).toString();
    const assistantMsg: Message = {
      id: assistantId,
      role: 'assistant',
      content: '',
      timestamp: new Date(),
      type: 'text',
      streaming: true,
    };

    setMessages((prev) => [...prev, userMsg, assistantMsg]);
    streamingAssistantIdRef.current = assistantId;
    lastAssistantIdRef.current = assistantId;
    // 降级定时器：10 秒后强制切换为 MarkdownContent（防止打字机卡死导致永久纯文本）
    renderFallbackRef.current = setTimeout(() => {
      const id = streamingAssistantIdRef.current;
      if (id) {
        setMessages((prev) => prev.map((m) =>
          m.id === id ? { ...m, streaming: false } : m
        ));
        streamingAssistantIdRef.current = null;
      }
    }, 10000);
    setInput('');
    setLoading(true);
    setIsStreaming(true);

    const updateAssistant = (updater: (msg: Message) => Message) => {
      setMessages((prev) =>
        prev.map((m) => (m.id === assistantId ? updater(m) : m))
      );
    };

    const finish = () => {
      setLoading(false);
      setIsStreaming(false);
      isSendingRef.current = false;
    };

    try {
      const result = await streamChat(
        messageText,
        sessionId,
        (event) => {
          if (event.type === 'token' && event.content) {
            typewriter.pushToken(event.content);
          } else if (event.type === 'intent') {
            updateAssistant((m) => ({ ...m, intent: event.intent }));
          } else if (event.type === 'agent') {
            updateAssistant((m) => ({ ...m, agent: event.agent }));
          } else if (event.type === 'tool_start') {
            updateAssistant((m) => ({
              ...m,
              toolEvents: [
                ...(m.toolEvents || []),
                { type: 'tool_start', tool: event.tool!, args: event.args },
              ],
            }));
          } else if (event.type === 'tool_end') {
            updateAssistant((m) => {
              const events = [...(m.toolEvents || [])];
              // Pair with the last matching tool_start event by name.
              const lastStartIdx = events
                .map((e) => e.tool)
                .lastIndexOf(event.tool!);
              if (lastStartIdx >= 0) {
                events[lastStartIdx] = {
                  ...events[lastStartIdx],
                  type: 'tool_end',
                  status: event.status,
                  duration_ms: event.duration_ms,
                  output: event.output,
                };
              } else {
                events.push({
                  type: 'tool_end',
                  tool: event.tool!,
                  status: event.status,
                  duration_ms: event.duration_ms,
                  output: event.output,
                });
              }
              return { ...m, toolEvents: events };
            });
          } else if (event.type === 'rag_sources') {
            updateAssistant((m) => ({
              ...m,
              ragSources: { sources: event.sources!, chunk_count: event.chunk_count! },
            }));
          } else if (event.type === 'done' && event.metadata?.tool_calls) {
            // Sync legacy tool_calls summary from done metadata for backward compatibility.
            updateAssistant((m) => ({
              ...m,
              tool_calls: event.metadata!.tool_calls!.map((tc) => ({
                tool: tc.tool,
                status: tc.status,
              })),
            }));
          }
        },
        () => {
          // done 事件：不立即切 Markdown —— 打字机仍在逐字揭示剩余 buffer，
          // 若此时 streaming=false，MarkdownContent 会随每次 onTick 增量重解析，
          // 造成表格/加粗闪烁与原始 *| 语法闪现。改为保持 streaming 直到
          // 打字机自然清空 buffer，由 useEffect(isTyping) 统一收尾为 streaming=false
          // 并渲染一次完整 Markdown。streamingAssistantIdRef 也保留到揭示结束，
          // 让 onTick 持续命中本消息（lastAssistantIdRef 兜底）。
          // 清除降级定时器（流已正常结束）
          if (renderFallbackRef.current !== null) {
            clearTimeout(renderFallbackRef.current);
            renderFallbackRef.current = null;
          }
          // 流已结束：立即 flush，把剩余 buffer 一次落盘，随后由 isTyping 完成监听
          // 收尾为 streaming=false 并渲染一次完整 Markdown。这样长回复不会在
          // 逐字尾部长时间暴露原始 **/|md 语法，也不会增量重解析闪烁。
          lastTickRef.current = { time: 0, len: 0 };
          typewriter.flush();
          if (safetyTimerRef.current !== null) {
            clearTimeout(safetyTimerRef.current);
            safetyTimerRef.current = null;
          }
        },
        () => {
          // 错误场景：立即 flush 已到达内容并收尾（与 ChatBot 的 onError 保持一致）。
          // 此前为空函数——流中途收到 error 事件且已有 token 时，streamChat 因
          // hasReceivedData=true 走成功分支提前 return，typewriter.finish() 永不
          // 被调用，20ms 空转定时器将永久运行、isTyping 恒为 true。
          typewriter.flush();
          if (safetyTimerRef.current !== null) {
            clearTimeout(safetyTimerRef.current);
            safetyTimerRef.current = null;
          }
          if (renderFallbackRef.current !== null) {
            clearTimeout(renderFallbackRef.current);
            renderFallbackRef.current = null;
          }
          const id = streamingAssistantIdRef.current;
          if (id) {
            setMessages((prev) => prev.map((m) => m.id === id ? { ...m, streaming: false } : m));
          }
        },
        undefined
      );

      if (result.ok || result.hasReceivedData) {
        // 不 flush，不设 streaming=false —— 让打字机继续逐字显示剩余 buffer。
        // 输入框立即解锁，streaming 标记由 useEffect(isTyping) 在打字机完成时收尾。
        finish();
        return;
      }

      // Fallback to the non-streaming LangGraph endpoint when the SSE stream fails.
      try {
        const res = await chatWithLangGraph(messageText);
        const reply =
          res.code === 200
            ? res.data?.reply || res.data?.response || res.reply || t('ai.thanksFeedback')
            : t('ai.serviceUnavailable');
        // fallback 同步拿到完整 reply，通过 typewriter 显示逐字效果
        // reset：onError 的 flush 已置 streamFinishedRef=true，会使 pushToken
        // 不再置 isTyping、打字机完成监听不触发；先恢复初始状态再走打字机流程
        typewriter.reset();
        typewriter.pushToken(reply);
        typewriter.finish();
        if (safetyTimerRef.current !== null) clearTimeout(safetyTimerRef.current);
        safetyTimerRef.current = setTimeout(() => {
          typewriter.flush();
          safetyTimerRef.current = null;
        }, 120000);
      } catch {
        // 错误消息不走 typewriter，直接设置内容并清理状态
        updateAssistant((m) => ({
          ...m,
          content: t('ai.networkError'),
          streaming: false,
        }));
        streamingAssistantIdRef.current = null;
        if (safetyTimerRef.current !== null) {
          clearTimeout(safetyTimerRef.current);
          safetyTimerRef.current = null;
        }
      }
      finish();
    } catch {
      finish();
    }
  };

  const clearChat = () => {
    Modal.confirm({
      title: t('ai.clearChatTitle'),
      content: t('ai.clearChatConfirm'),
      onOk: () => {
        setMessages([
          {
            id: '0',
            role: 'assistant',
            content: t('ai.clearedMessage'),
            timestamp: new Date(),
            type: 'text',
          },
        ]);
      },
    });
  };

  // 侧栏身份卡：保留品牌与在线状态，不再重复输入框下方那句引导语
  const identityCard = (
    <div className={pageStyles.identityCard}>
      <AssistantAvatar size={44} />
      <div className={pageStyles.identityText}>
        <span className={pageStyles.identityKicker}>FLYBOOK · CONCIERGE</span>
        <span className={pageStyles.identityName}>{t('ai.title')}</span>
        <span className={pageStyles.identityMeta}>
          <span className={pageStyles.statusDot} aria-hidden="true" />
          {t('ai.capabilityLine')}
        </span>
      </div>
    </div>
  );

  const mobileHelper = (
    <div className={pageStyles.mobileHelper}>
      <div className={pageStyles.mobileHelperHeader}>
        <Space>
          <AssistantAvatar size={28} />
          <Text strong>{t('ai.title')}</Text>
        </Space>
        <Button
          type="text"
          size="small"
          icon={mobileHelperOpen ? <CloseOutlined /> : <MenuOutlined />}
          onClick={() => setMobileHelperOpen((v) => !v)}
          aria-expanded={mobileHelperOpen}
          aria-label={t('ai.promptExamples.title')}
        />
      </div>
      {mobileHelperOpen && (
        <div className={pageStyles.mobileHelperBody}>
          {identityCard}
          <ChatGuidePanel
            variant="inline"
            baseDate={baseDate}
            onSelect={handleSend}
            visible={guideVisible}
            onClose={() => setGuideVisible(false)}
          />
        </div>
      )}
    </div>
  );

  return (
    <div className={pageStyles.page}>
      <div className={`${pageStyles.layout} ${expanded ? pageStyles.layoutExpanded : ''}`}>
        <section className={pageStyles.chatCard}>
          <header className={pageStyles.chatHead}>
            <div className={pageStyles.chatHeadMain}>
              <span className={pageStyles.chatHeadMark} aria-hidden="true">
                <CustomerServiceOutlined />
              </span>
              <div className={pageStyles.chatHeadText}>
                <span className={pageStyles.chatKicker}>FLYBOOK · LIVE CONCIERGE</span>
                <h1 className={pageStyles.chatTitle}>{t('ai.title')}</h1>
              </div>
            </div>
            <div className={pageStyles.chatHeadActions}>
              <span className={pageStyles.liveTag}>
                <span className={pageStyles.liveDot} aria-hidden="true" />
                {t('ai.onlineStatus')}
              </span>
              <Tooltip title={t('ai.clearChat')}>
                <Button
                  type="text"
                  className={pageStyles.headBtn}
                  icon={<ClearOutlined />}
                  onClick={clearChat}
                  aria-label={t('ai.clearChat')}
                />
              </Tooltip>
              <Tooltip title={expanded ? t('ai.collapse') : t('ai.fullscreen')}>
                <Button
                  type="text"
                  className={pageStyles.headBtn}
                  icon={<ExpandOutlined />}
                  onClick={() => setExpanded(!expanded)}
                  aria-label={expanded ? t('ai.collapse') : t('ai.fullscreen')}
                />
              </Tooltip>
            </div>
          </header>
          <div className={pageStyles.mobileOnly}>{mobileHelper}</div>

          {/* Chat Messages */}
          <div ref={messagesRef} className={`${styles.messages} ${pageStyles.messagesPanel}`}>
            <List
              dataSource={messages.filter(shouldRenderMessage)}
              renderItem={(msg) => {
                const originalIndex = messages.findIndex((m) => m.id === msg.id);
                return (
                  <List.Item className={styles.messageItem}>
                    <div
                      className={`${styles.message} ${msg.role === 'user' ? styles.user : styles.assistant}`}
                    >
                    {msg.role === 'assistant' && (
                      <AssistantAvatar size={32} className={styles.avatar} />
                    )}
                    <div className={styles.messageContent}>
                      <div
                        className={`${styles.bubble} ${msg.role === 'user' ? styles.userBubble : styles.assistantBubble}`}

                      >
                        {msg.role === 'assistant' && (msg.intent || (msg.streaming && msg.agent) || (msg.toolEvents && msg.toolEvents.length > 0)) && (
                          <div style={{
                            marginBottom: msg.content ? 8 : 0,
                            padding: '6px 8px',
                            background: 'rgba(79, 70, 229, 0.04)',
                            borderRadius: 10,
                            display: 'flex',
                            flexDirection: 'column',
                            gap: 4,
                            fontSize: 12,
                            color: '#475569',
                          }}>
                            {msg.streaming && msg.intent && (
                              <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                                <Spin size="small" />
                                <span>{t('chatBot.workingIntent', { intent: getIntentLabel(t, msg.intent) })}</span>
                              </div>
                            )}
                            {msg.streaming && msg.agent && (
                              <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                                <Spin size="small" />
                                <span>{t('chatBot.callingAgent', { agent: msg.agent })}</span>
                              </div>
                            )}
                            {msg.toolEvents && msg.toolEvents.length > 0 && msg.toolEvents.map((te, idx) => (
                              <div key={idx} style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                                {te.type === 'tool_start' && (
                                  <>
                                    <LoadingOutlined style={{ color: '#4F46E5' }} />
                                    <span>{getToolLabel(t, te.tool)}...</span>
                                  </>
                                )}
                                {te.type === 'tool_end' && (
                                  <>
                                    <CheckCircleOutlined style={{ color: '#10B981' }} />
                                    <span>
                                      {getToolLabel(t, te.tool)}
                                      {te.duration_ms ? ` (${te.duration_ms}ms)` : ''}
                                    </span>
                                  </>
                                )}
                              </div>
                            ))}
                          </div>
                        )}
                        {msg.streaming ? (
                          <span
                            data-streaming-id={msg.id}
                            style={{ whiteSpace: 'pre-wrap' }}
                          >
                            {msg.content}
                          </span>
                        ) : (
                          <MarkdownContent
                            content={msg.content}
                            className={styles.markdownContent}
                          />
                        )}
                        {msg.streaming && msg.id === streamingAssistantIdRef.current && typewriter.isTyping && (
                          <span className={pageStyles.streamCursor} aria-hidden="true">|</span>
                        )}
                        {msg.role === 'assistant' && msg.toolEvents && msg.toolEvents
                          .filter((te) => te.type === 'tool_end' && te.output)
                          .map((te, idx) => (
                            <ToolResultCard key={`trc_${idx}`} tool={te.tool} output={te.output} />
                          ))}
                        {msg.role === 'assistant' && msg.ragSources && msg.ragSources.chunk_count > 0 && msg.ragSources.sources && (
                          <div style={{
                            marginTop: 6,
                            padding: '4px 8px',
                            fontSize: 12,
                            color: '#64748b',
                            background: 'rgba(16, 185, 129, 0.06)',
                            borderRadius: 8,
                          }}>
                            📚 {t('chatBot.referenceSources', { sources: msg.ragSources.sources, count: msg.ragSources.chunk_count })}
                          </div>
                        )}
                      </div>
                      {msg.role === 'assistant' && (!msg.toolEvents || msg.toolEvents.length === 0) && msg.tool_calls && msg.tool_calls.length > 0 && (
                        <div className={styles.actions}>
                          {(() => {
                            // Build action buttons, de-duplicating by labelKey+target
                            // so a helper tool_call (e.g. get_current_time) that
                            // resolves to the same label as the main action does
                            // not produce a duplicate button.
                            const seen = new Set<string>();
                            return msg.tool_calls
                              .map((tc) => {
                                let userText: string | undefined;
                                for (let i = originalIndex - 1; i >= 0; i--) {
                                  if (messages[i].role === 'user') {
                                    userText = messages[i].content;
                                    break;
                                  }
                                }
                                const action = getContextualAction(tc.tool || tc.name || '', msg.content, userText, tc.data);
                                // Order queries should display results inline, not redirect to /orders
                                if (action.target === '/orders') return null;
                                return action;
                              })
                              .filter((a) => {
                                if (!a) return false;
                                const key = `${a.labelKey}@${a.target}`;
                                if (seen.has(key)) return false;
                                seen.add(key);
                                return true;
                              })
                              .map((action, idx) => {
                                const params = action!.searchParams;
                                const targetUrl = params
                                  ? `/search?from=${encodeURIComponent(params.from || '')}&to=${encodeURIComponent(params.to || '')}&date=${encodeURIComponent(params.date || '')}`
                                  : action!.flightNo
                                    ? `${action!.target}?flightNo=${encodeURIComponent(action!.flightNo)}`
                                    : action!.target;
                                return (
                                  <button
                                    key={idx}
                                    className={styles.actionButton}
                                    onClick={() => navigate(targetUrl)}
                                  >
                                    {t(action!.labelKey)}
                                  </button>
                                );
                              });
                          })()}
                        </div>
                      )}
                      {msg.role === 'assistant' && (!msg.toolEvents || msg.toolEvents.length === 0) && (!msg.tool_calls || msg.tool_calls.length === 0) && !msg.streaming && (() => {
                        let userText: string | null = null;
                        for (let i = originalIndex - 1; i >= 0; i--) {
                          if (messages[i].role === 'user') {
                            userText = messages[i].content;
                            break;
                          }
                        }
                        const action = userText ? inferIntentAction(userText, msg.content) : null;
                        if (!action) return null;
                        const params = action.searchParams;
                        const targetUrl = params
                          ? `/search?from=${encodeURIComponent(params.from || '')}&to=${encodeURIComponent(params.to || '')}&date=${encodeURIComponent(params.date || '')}`
                          : action.flightNo
                            ? `${action.target}?flightNo=${encodeURIComponent(action.flightNo)}`
                            : action.target;
                        return (
                          <div className={styles.actions}>
                            <button
                              className={`${styles.actionButton} ${styles.actionButtonFallback}`}
                              onClick={() => navigate(targetUrl)}
                            >
                              {t(action.labelKey)}
                            </button>
                          </div>
                        );
                      })()}
                      <div className={styles.messageFooter}>
                        <Text type="secondary" className="text-xs">
                          {formatTime(msg.timestamp)}
                        </Text>
                      </div>
                    </div>
                    {msg.role === 'user' && (
                      <Avatar icon={<UserOutlined />} size="small" className={styles.avatar} />
                    )}
                    </div>
                  </List.Item>
                );
              }}
            />
            {loading && !isStreaming && (
              <div className={`${styles.message} ${styles.assistant}`}>
                <AssistantAvatar size={32} className={styles.avatar} />
                <div
                  className={`${styles.bubble} ${styles.assistantBubble}`}
                  style={{ borderTopLeftRadius: 0 }}
                >
                  <span className="typing-animation">{t('ai.thinking')}</span>
                </div>
              </div>
            )}
          </div>

          {/* Input */}
          <form
            className={pageStyles.composer}
            onSubmit={(e) => {
              e.preventDefault();
              handleSend(input);
            }}
          >
            <Input
              value={input}
              onChange={(e) => setInput(e.target.value)}
              placeholder={t('ai.inputPlaceholder')}
              aria-label={t('ai.inputPlaceholder')}
              disabled={loading}
              size="large"
              suffix={
                <Button
                  type="primary"
                  htmlType="submit"
                  icon={<SendOutlined />}
                  loading={loading}
                  disabled={loading}
                  className={pageStyles.composerSendBtn}
                >
                  {t('ai.send')}
                </Button>
              }
            />
          </form>

          {/* Help Tips */}
          <p className={pageStyles.composerNote}>{t('ai.helpTip')}</p>
        </section>

        {/* Desktop sidebar */}
        <aside className={`${pageStyles.sidebar} ${sidebarCollapsed ? pageStyles.sidebarCollapsed : ''}`}>
          {sidebarCollapsed ? (
            <Tooltip title={t('ai.promptExamples.title')} placement="left">
              <Button
                type="text"
                className={pageStyles.sidebarToggle}
                icon={<LeftOutlined />}
                onClick={() => setSidebarCollapsed(false)}
                aria-label={t('ai.promptExamples.title')}
              />
            </Tooltip>
          ) : (
            <>
              <div className={pageStyles.sidebarToggleRow}>
                <Tooltip title={t('ai.collapse')} placement="left">
                  <Button
                    type="text"
                    className={pageStyles.sidebarToggle}
                    icon={<RightOutlined />}
                    onClick={() => setSidebarCollapsed(true)}
                    aria-label={t('ai.collapse')}
                  />
                </Tooltip>
              </div>
              {identityCard}
              <ChatGuidePanel
                variant="sidebar"
                baseDate={baseDate}
                onSelect={handleSend}
                visible={guideVisible}
                onClose={() => setGuideVisible(false)}
              />
            </>
          )}
        </aside>
      </div>
    </div>
  );
};

export default AIServicePage;
