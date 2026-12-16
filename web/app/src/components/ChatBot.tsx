import React, { useState, useRef, useEffect } from 'react';
import { createPortal } from 'react-dom';
import { Button, Input, Avatar, Badge, Tooltip, Modal, Popover, Spin } from 'antd';
import {
  SendOutlined,
  RobotOutlined,
  UserOutlined,
  CloseOutlined,
  MinusOutlined,
  ClearOutlined,
  HistoryOutlined,
  ExpandOutlined,
  LoadingOutlined,
  CheckCircleOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { motion, AnimatePresence } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import {
  chatWithLangGraph,
  streamChat,
  getChatHistory,
  deleteChatHistory,
} from '../api/chat';
import { getCurrentTime } from '../api/time';
import {
  saveSession,
  getSessions,
  deleteSession,
  replaceInaccessibleSession,
  ACTIVE_SESSION_KEY,
} from '../utils/chatSessionStorage';
import { getContextualAction, inferIntentAction } from '../utils/chatToolActions';
import { logger } from '../utils/logger';
import AssistantAvatar from './AssistantAvatar';
import ChatGuidePanel from './ChatGuidePanel';
import ToolResultCard from './ToolResultCard';
import MarkdownContent from './MarkdownContent';
import useTypewriter from '../hooks/useTypewriter';
import styles from './ChatBot.module.css';

interface Message {
  id: string;
  role: 'user' | 'assistant';
  content: string;
  timestamp: Date;
  streaming?: boolean;
  tool_calls?: Array<{ tool?: string; name?: string; status?: string; agent?: string; label?: string; data?: unknown; result?: unknown }>;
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
  return t(intentLabelMap[intent] || intent);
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

// Animation variants
const containerVariants = {
  hidden: { opacity: 0, scale: 0.92, y: 20 },
  visible: {
    opacity: 1,
    scale: 1,
    y: 0,
    transition: { type: 'spring', stiffness: 350, damping: 25 },
  },
  exit: {
    opacity: 0,
    scale: 0.96,
    y: 20,
    transition: { duration: 0.2 },
  },
};

const messageVariants = {
  hidden: { opacity: 0, y: 16 },
  visible: (custom: number) => ({
    opacity: 1,
    y: 0,
    transition: {
      type: 'spring',
      stiffness: 400,
      damping: 26,
      delay: custom * 0.03,
    },
  }),
};

const fabVariants = {
  initial: { scale: 0, opacity: 0 },
  animate: {
    scale: 1,
    opacity: 1,
    transition: { type: 'spring', stiffness: 400, damping: 20 },
  },
  hover: { scale: 1.08 },
  tap: { scale: 0.95 },
};

const ChatBot: React.FC<{ anchor?: HTMLElement | null }> = ({ anchor }) => {
  const { t } = useTranslation();
  const navigate = useNavigate();

  const createWelcomeMessage = (): Message => ({
    id: '0',
    role: 'assistant',
    content: t('ai.welcomeMessage'),
    timestamp: new Date(),
  });

  const [sessionId, setSessionId] = useState<string>(() => {
    const existing = localStorage.getItem(ACTIVE_SESSION_KEY);
    if (existing) return existing;
    const newId = crypto.randomUUID();
    localStorage.setItem(ACTIVE_SESSION_KEY, newId);
    return newId;
  });
  const [open, setOpen] = useState(false);
  const [minimized, setMinimized] = useState(false);
  const [historyOpen, setHistoryOpen] = useState(false);
  const [hasUnread, setHasUnread] = useState(false);
  const [baseDate, setBaseDate] = useState<Date>(new Date());
  const [loading, setLoading] = useState(false);
  const [isStreaming, setIsStreaming] = useState(false);
  const [input, setInput] = useState('');
  const [messages, setMessages] = useState<Message[]>([createWelcomeMessage()]);
  const messagesEndRef = useRef<HTMLDivElement>(null);
  const isSendingRef = useRef(false);
  const abortControllerRef = useRef<AbortController | null>(null);
  const streamingAssistantIdRef = useRef<string | null>(null);
  // 安全兜底定时器：流结束后 120s 打字机仍未完成则强制 flush
  // 70ms/字慢速打字机下 1500 字回复需 ~105s，120s 足够自然清空
  const safetyTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const lastTickRef = useRef<{ time: number; len: number }>({ time: 0, len: 0 });
  const renderFallbackRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const lastAssistantIdRef = useRef<string | null>(null);

  // 打字机 Hook：通过 onTick 回调更新状态，带节流以减少 React 18 batching 引发的卡顿。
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

  // Abort any in-flight stream when the component unmounts to avoid
  // updating state on an unmounted component.
  useEffect(() => {
    return () => {
      abortControllerRef.current?.abort();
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
  }, []);

  // Sync current server time on mount; falls back to local clock automatically.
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
    if (!minimized) {
      messagesEndRef.current?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    }
  }, [messages, open, minimized]);

  // Show a subtle unread indicator on the minimized capsule when a new
  // assistant message finishes streaming.
  useEffect(() => {
    const last = messages[messages.length - 1];
    if (minimized && last?.role === 'assistant' && !last.streaming) {
      setHasUnread(true);
    }
  }, [messages, minimized]);

  const switchSession = async (id: string) => {
    setSessionId(id);
    localStorage.setItem(ACTIVE_SESSION_KEY, id);
    setHistoryOpen(false);

    try {
      const res = await getChatHistory(id);
      if (
        res.code === 200 &&
        res.data &&
        res.data.messages &&
        res.data.messages.length > 0
      ) {
        const historyMessages: Message[] = res.data.messages.map((m, idx) => ({
          id: `history_${idx}`,
          role: m.role as 'user' | 'assistant',
          content: m.content,
          timestamp: m.timestamp ? new Date(m.timestamp) : new Date(),
        }));
        setMessages(historyMessages);
        return;
      }
      if (res.code === 403) {
        // This conversation is not readable by the current account (it belongs
        // to someone else, or predates per-user history). Drop it from the local
        // list AND move off the id: the backend rejects writes to it too, so
        // staying on it would make every subsequent message fail.
        const replacementId = replaceInaccessibleSession(id);
        setSessionId(replacementId);
        logger.warn('Chat history is not accessible for this account', { sessionId: id });
      }
    } catch (err) {
      logger.warn('Failed to load chat history', { error: err instanceof Error ? err.message : String(err) });
    }
    // Fallback to welcome message when no history is available.
    setMessages([createWelcomeMessage()]);
  };

  const handleClearChat = () => {
    Modal.confirm({
      title: t('ai.clearChatTitle'),
      content: t('ai.clearChatConfirm'),
      okText: t('common.confirm'),
      cancelText: t('common.cancel'),
      onOk: async () => {
        const clearedId = sessionId;
        try {
          await deleteChatHistory(clearedId);
        } catch (err) {
          logger.warn('Failed to delete chat history', { error: err instanceof Error ? err.message : String(err) });
        }
        // Drop the local summary too, and continue in a fresh conversation:
        // reusing the deleted id would make the backend recreate that thread on
        // the next message and the history list would keep showing it.
        deleteSession(clearedId);
        const newId = crypto.randomUUID();
        localStorage.setItem(ACTIVE_SESSION_KEY, newId);
        setSessionId(newId);
        setMessages([createWelcomeMessage()]);
      },
    });
  };

  const historyContent = (
    <div className={styles.historyList}>
      {getSessions().length === 0 && (
        <div className={styles.historyEmpty}>{t('common.noData')}</div>
      )}
      {getSessions().map((s) => (
        <button
          key={s.id}
          type="button"
          className={styles.historyItem}
          onClick={() => switchSession(s.id)}
        >
          <span className={styles.historyPreview}>{s.previewText}</span>
          <span className={styles.historyTime}>
            {new Date(s.updatedAt).toLocaleString()}
          </span>
        </button>
      ))}
    </div>
  );

  const handleSend = async (text: string) => {
    const trimmed = text.trim();
    if (!trimmed || isSendingRef.current) return;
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
    if (renderFallbackRef.current !== null) {
      clearTimeout(renderFallbackRef.current);
      renderFallbackRef.current = null;
    }

    try {
      // Persist session summary on the first user message of this session.
      const isFirstUserMessage = messages.every((m) => m.role !== 'user');
      if (isFirstUserMessage) {
        saveSession(sessionId, trimmed);
      }

      const userMsg: Message = {
        id: Date.now().toString(),
        role: 'user',
        content: trimmed,
        timestamp: new Date(),
      };
      const assistantId = (Date.now() + 1).toString();
      const assistantMsg: Message = {
        id: assistantId,
        role: 'assistant',
        content: '',
        timestamp: new Date(),
        streaming: true,
      };
      setMessages((prev) => [...prev, userMsg, assistantMsg]);
      streamingAssistantIdRef.current = assistantId;
      lastAssistantIdRef.current = assistantId;
      // 降级定时器：10 秒后强制切换为 MarkdownContent（防止打字机卡死）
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

      const updateAssistant = (updater: (m: Message) => Message) => {
        setMessages((prev) => prev.map((m) => (m.id === assistantId ? updater(m) : m)));
      };

      const abortController = new AbortController();
      abortControllerRef.current = abortController;

      const result = await streamChat(
        trimmed,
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
          // 造成表格/加粗闪烁与 *| 语法闪现。保持 streaming 直到打字机清空 buffer，
          // 由 useEffect(isTyping) 统一收尾为一次完整 Markdown 渲染。
          if (renderFallbackRef.current !== null) {
            clearTimeout(renderFallbackRef.current);
            renderFallbackRef.current = null;
          }
          typewriter.flush();
          if (safetyTimerRef.current !== null) clearTimeout(safetyTimerRef.current);
          safetyTimerRef.current = setTimeout(() => {
            typewriter.flush();
            safetyTimerRef.current = null;
          }, 120000);
        },
        () => {
          // 错误场景：立即 flush 已到达内容并收尾
          typewriter.flush();
          if (safetyTimerRef.current !== null) {
            clearTimeout(safetyTimerRef.current);
            safetyTimerRef.current = null;
          }
          const id = streamingAssistantIdRef.current;
          if (id) {
            setMessages((prev) => prev.map((m) => (m.id === id ? { ...m, streaming: false } : m)));
          }
          setLoading(false);
          setIsStreaming(false);
        },
        undefined,
        abortController.signal
      );

      if (result.ok || result.hasReceivedData) {
        // 不 flush，不设 streaming=false —— 让打字机继续逐字显示剩余 buffer。
        // 输入框立即解锁，streaming 标记由 useEffect(isTyping) 在打字机完成时收尾。
        setLoading(false);
        setIsStreaming(false);
        return;
      }

      // Fallback to the non-streaming LangGraph endpoint when the SSE stream fails.
      try {
        const res = await chatWithLangGraph(trimmed);
        const reply =
          res.code === 200
            ? res.data?.reply || res.data?.response || res.reply || t('ai.thanksFeedback')
            : t('ai.serviceUnavailable');
        updateAssistant((m) => ({ ...m, content: reply, streaming: false }));
      } catch {
        updateAssistant((m) => ({
          ...m,
          content: t('ai.networkError'),
          streaming: false,
        }));
      }
      setLoading(false);
      setIsStreaming(false);
    } finally {
      isSendingRef.current = false;
      // 注意：不在此处清空 streamingAssistantIdRef —— 打字机可能仍在运行，
      // 需要 ref 让 onTick 继续更新消息。清空由 useEffect(isTyping) 或安全定时器负责。
    }
  };

  return (
    <>
      <AnimatePresence>
        {open && !minimized && (
          <motion.div
            className={styles.container}
            variants={containerVariants}
            initial="hidden"
            animate="visible"
            exit="exit"
          >
            <div className={styles.header}>
              <div className={styles.headerLeft}>
                <Avatar icon={<RobotOutlined />} size="small" />
                <span className={styles.headerTitle}>{t('ai.title')}</span>
              </div>
              <div className={styles.headerControls}>
                <Tooltip title={t('ai.fullscreen')}>
                  <Button
                    type="text"
                    size="small"
                    icon={<ExpandOutlined />}
                    onClick={() => { setMinimized(true); navigate('/ai-service'); }}
                    className={styles.headerBtn}
                    aria-label={t('ai.fullscreen')}
                  />
                </Tooltip>
                <Tooltip title={t('ai.clearChat')}>
                  <Button
                    type="text"
                    size="small"
                    icon={<ClearOutlined />}
                    onClick={handleClearChat}
                    className={styles.headerBtn}
                    aria-label={t('ai.clearChat')}
                  />
                </Tooltip>
                <Popover
                  content={historyContent}
                  trigger="click"
                  placement="bottomRight"
                  open={historyOpen}
                  onOpenChange={setHistoryOpen}
                  overlayClassName={styles.historyPopover}
                >
                  <Button
                    type="text"
                    size="small"
                    icon={<HistoryOutlined />}
                    className={styles.headerBtn}
                    aria-label={t('chatBot.chatHistory')}
                  />
                </Popover>
                <Tooltip title={t('chatBot.minimize')}>
                  <Button
                    type="text"
                    size="small"
                    icon={<MinusOutlined />}
                    onClick={() => setMinimized(true)}
                    className={styles.headerBtn}
                    aria-label={t('chatBot.minimize')}
                  />
                </Tooltip>
                <Button
                  type="text"
                  size="small"
                  icon={<CloseOutlined />}
                  onClick={() => {
                    setOpen(false);
                    setMinimized(false);
                  }}
                  className={styles.headerBtn}
                  aria-label={t('common.close')}
                />
              </div>
            </div>

            <div className={styles.messages}>
              {messages.filter(shouldRenderMessage).map((msg, index) => {
                const originalIndex = messages.findIndex((m) => m.id === msg.id);
                return (
                <motion.div
                  key={msg.id}
                  className={`${styles.message} ${msg.role === 'user' ? styles.user : styles.assistant}`}
                  variants={messageVariants}
                  initial="hidden"
                  animate="visible"
                  custom={index}
                >
                  {msg.role === 'assistant' && (
                    <AssistantAvatar size={32} className={styles.avatar} />
                  )}
                  <div className={`${styles.bubble} ${msg.role === 'user' ? styles.userBubble : styles.assistantBubble}`}>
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
                      >
                        {msg.content}
                      </span>
                    ) : (
                      <MarkdownContent
                        content={msg.content}
                        className={styles.markdownContent}
                      />
                    )}
                    {msg.streaming && msg.id === streamingAssistantIdRef.current && typewriter.isTyping && <span className={styles.cursor}>▋</span>}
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
                    {msg.role === 'assistant' && (!msg.toolEvents || msg.toolEvents.length === 0) && msg.tool_calls && msg.tool_calls.length > 0 && (() => {
                      let userText: string | undefined;
                      for (let i = originalIndex - 1; i >= 0; i--) {
                        if (messages[i].role === 'user') {
                          userText = messages[i].content;
                          break;
                        }
                      }
                      return (
                        <div className={styles.actions}>
                          {msg.tool_calls.map((tc, idx) => {
                            const toolName = tc.tool || tc.name || '';
                            const action = getContextualAction(toolName, msg.content, userText, tc.data);
                            const params = action.searchParams;
                            const targetUrl = params
                              ? `/search?from=${encodeURIComponent(params.from || '')}&to=${encodeURIComponent(params.to || '')}&date=${encodeURIComponent(params.date || '')}`
                              : action.flightNo
                                ? `${action.target}?flightNo=${encodeURIComponent(action.flightNo)}`
                                : action.target;
                            return (
                              <button
                                key={idx}
                                className={styles.actionButton}
                                onClick={() => navigate(targetUrl)}
                              >
                                {t(action.labelKey)}
                              </button>
                            );
                          })}
                        </div>
                      );
                    })()}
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
                  </div>
                  {msg.role === 'user' && (
                    <Avatar icon={<UserOutlined />} size="small" className={styles.avatar} />
                  )}
                  <span className={styles.timestamp}>{formatTime(msg.timestamp)}</span>
                </motion.div>
              );
            })}
              {loading && !isStreaming && (
                <motion.div
                  className={`${styles.message} ${styles.assistant}`}
                  initial={{ opacity: 0, y: 10 }}
                  animate={{ opacity: 1, y: 0 }}
                >
                  <AssistantAvatar size={32} className={styles.avatar} />
                  <div
                    className={`${styles.bubble} ${styles.assistantBubble}`}
                    style={{ display: 'flex', gap: 4, padding: '12px 16px' }}
                  >
                    {[0, 1, 2].map((i) => (
                      <motion.span
                        key={i}
                        style={{
                          width: 8,
                          height: 8,
                          borderRadius: '50%',
                          background: '#4F46E5',
                        }}
                        animate={{
                          y: [0, -6, 0],
                          opacity: [0.4, 1, 0.4],
                        }}
                        transition={{
                          duration: 1.2,
                          repeat: Infinity,
                          delay: i * 0.15,
                          ease: 'easeInOut',
                        }}
                      />
                    ))}
                  </div>
                </motion.div>
              )}
              <div ref={messagesEndRef} />
              <ChatGuidePanel
                baseDate={baseDate}
                onSelect={handleSend}
                variant="inline"
                visible={messages.length <= 1}
              />
            </div>

            <div className={styles.input}>
              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  handleSend(input);
                }}
                style={{ display: 'flex', width: '100%' }}
              >
                <Input
                  value={input}
                  onChange={(e) => setInput(e.target.value)}
                  placeholder={t('ai.inputPlaceholder')}
                  disabled={loading}
                  suffix={
                    <Button
                      type="primary"
                      htmlType="button"
                      icon={<SendOutlined />}
                      aria-label={t('ai.send')}
                      size="small"
                      className={styles.sendButton}
                      onClick={() => handleSend(input)}
                      disabled={!input.trim() || loading}
                    />
                  }
                />
              </form>
            </div>
          </motion.div>
        )}
      </AnimatePresence>

      {anchor && createPortal(
        <Badge dot={hasUnread}>
          <Button type="text" icon={<RobotOutlined />} aria-label={t('ai.assistantAriaLabel')}
            aria-expanded={open && !minimized}
            onClick={() => {
              if (open && !minimized) setMinimized(true);
              else { setOpen(true); setMinimized(false); setHasUnread(false); }
            }}
          />
        </Badge>, anchor
      )}
      {!anchor && open && minimized && (
        <motion.button
          className={styles.minimizedCapsule}
          onClick={() => {
            setMinimized(false);
            setHasUnread(false);
          }}
          variants={fabVariants}
          initial="initial"
          animate="animate"
          whileHover="hover"
          whileTap="tap"
        >
          <RobotOutlined />
          <span>{t('ai.title')}</span>
          {hasUnread && <span className={styles.unreadDot} />}
        </motion.button>
      )}

      {!anchor && !open && (
        <Badge dot>
          <motion.button
            className={styles.fab}
            onClick={() => setOpen(true)}
            aria-label={t('ai.assistantAriaLabel')}
            variants={fabVariants}
            initial="initial"
            animate="animate"
            whileHover="hover"
            whileTap="tap"
          >
            <AnimatePresence mode="wait">
              <motion.span
                key="robot"
                initial={{ rotate: -90, opacity: 0 }}
                animate={{ rotate: 0, opacity: 1 }}
                exit={{ rotate: 90, opacity: 0 }}
                transition={{ duration: 0.2 }}
              >
                <RobotOutlined />
              </motion.span>
            </AnimatePresence>
          </motion.button>
        </Badge>
      )}
    </>
  );
};

export default ChatBot;
