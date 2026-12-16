import { useCallback, useEffect, useRef, useState } from 'react';

export interface UseTypewriterOptions {
  /** 定时器间隔（毫秒），默认 20ms（约 50 字/秒） */
  typingSpeedMs?: number;
  /** 每次 tick 后回调，参数为当前已展示文本 */
  onTick?: (text: string) => void;
}

export interface UseTypewriterReturn {
  /** 当前已"打字"展示出来的文本 */
  displayedText: string;
  /** 追加一个来自 LLM 的 token 到内部缓冲区 */
  pushToken: (text: string) => void;
  /** 标记流已结束，打字机将在 buffer 清空后自动停止 */
  finish: () => void;
  /** 立即展示全部缓冲内容（流式结束/中断时调用） */
  flush: () => void;
  /** 清空缓冲区与已展示文本（开启新对话时调用） */
  reset: () => void;
  /** 缓冲区仍有未渲染内容时为 true */
  isTyping: boolean;
}

/** 默认打字间隔：20ms ≈ 50 字/秒，明显快于 ChatGPT 中文速度 */
const DEFAULT_TYPING_SPEED_MS = 20;

/** 标点符号后的额外停顿（毫秒），30ms 保留轻微节奏感但不卡顿 */
const PUNCTUATION_PAUSE_MS = 30;

/** 触发停顿的标点字符（中英文 + 换行） */
const PUNCTUATION_CHARS = '。，！？、；：\n.!?,;:';

/**
 * 打字机动画 Hook（v9）：以快速逐字渲染 LLM token，带标点停顿和随机抖动。
 *
 * 设计要点（对齐 ChatGPT 实际做法）：
 * - 使用 setTimeout 递归调度而非 setInterval，支持每个 tick 动态计算延迟
 * - 基础速度 20ms/字（约 50 字/秒），明显快于 ChatGPT 中文速度，仍保留逐字打字机视觉效果
 * - 标点符号后额外停顿 30ms，保留轻微节奏感但不卡顿（响应用户"符号时调快"要求）
 * - 随机抖动 ±20%（0.8-1.2），减少变速感让速度更稳定
 * - 始终 1 字/tick：流式过程中和流结束后均不跳跃多字，杜绝"末尾一段一段"
 * - 定时器持续运行：追上 buffer 时 tick 为 no-op（空转等待），不停止定时器
 * - 仅在流已结束（finish/flush）且 buffer 为空时停止定时器 + setIsTyping(false)
 * - 通过 onTick 回调直接通知调用方更新 UI，避免 useEffect 级联触发 React 重渲染
 * - 长回复兜底由调用方的 120s 安全定时器保障（20ms/字下 1500 字 ≈ 30s）
 */
export function useTypewriter(options?: UseTypewriterOptions): UseTypewriterReturn {
  const typingSpeedMs = options?.typingSpeedMs ?? DEFAULT_TYPING_SPEED_MS;
  // 用 ref 保存最新的 onTick，避免定时器回调闭包陈旧
  const onTickRef = useRef(options?.onTick);
  useEffect(() => {
    onTickRef.current = options?.onTick;
  }, [options?.onTick]);

  // 累积所有已 push token 的完整文本
  const bufferRef = useRef<string>('');
  // 已经展示出来的字符数
  const displayedLenRef = useRef<number>(0);
  // 当前定时器句柄
  const timeoutIdRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  // 标记流是否已结束（finish/flush 调用后为 true）
  const streamFinishedRef = useRef<boolean>(false);

  const [displayedText, setDisplayedText] = useState<string>('');
  const [isTyping, setIsTyping] = useState<boolean>(false);

  // 取消正在运行的定时器
  const clearTimeout_ = useCallback(() => {
    if (timeoutIdRef.current !== null) {
      clearTimeout(timeoutIdRef.current);
      timeoutIdRef.current = null;
    }
  }, []);

  // 计算下一个 tick 的延迟：基础间隔 × 随机抖动 + 标点停顿
  const computeDelay = useCallback(
    (lastChar: string | null): number => {
      // 基础间隔 × (0.8 + Math.random() × 0.4)，范围 80%-120%（±20% 抖动）
      const jitter = 0.8 + Math.random() * 0.4;
      let delay = typingSpeedMs * jitter;
      // 标点符号后额外停顿
      if (lastChar && PUNCTUATION_CHARS.includes(lastChar)) {
        delay += PUNCTUATION_PAUSE_MS;
      }
      return delay;
    },
    [typingSpeedMs],
  );

  // 定时器回调：每次追加 1 字；追上 buffer 时根据 streamFinishedRef 决定是否停止
  const tick = useCallback(() => {
    const buffer = bufferRef.current;
    const displayedLen = displayedLenRef.current;

    // 已全部渲染完毕
    if (displayedLen >= buffer.length) {
      if (streamFinishedRef.current) {
        // 流已结束且 buffer 空：停止定时器
        timeoutIdRef.current = null;
        setIsTyping(false);
        return;
      }
      // 流仍在进行：no-op 空转，调度下一个 setTimeout 等待后续 token
      timeoutIdRef.current = setTimeout(tick, typingSpeedMs);
      return;
    }

    // 始终 1 字/tick：流式过程中和流结束后均不跳跃多字，杜绝"末尾一段一段"
    // 长回复兜底由 ChatBot.tsx 的 120s 安全定时器保障
    const nextLen = displayedLen + 1;
    const nextText = buffer.slice(0, nextLen);
    setDisplayedText(nextText);
    displayedLenRef.current = nextLen;

    // 通知调用方更新 UI
    const cb = onTickRef.current;
    if (cb) cb(nextText);

    // 调度下一个 tick，延迟基于刚显示的字符
    const lastChar = nextText[nextText.length - 1];
    timeoutIdRef.current = setTimeout(tick, computeDelay(lastChar));
  }, [computeDelay, typingSpeedMs]);

  // 调度下一个 tick（启动用）
  const scheduleNextTick = useCallback(() => {
    if (timeoutIdRef.current !== null) return;
    timeoutIdRef.current = setTimeout(tick, typingSpeedMs);
  }, [tick, typingSpeedMs]);

  // 追加新 token 到缓冲区；若定时器未运行则启动
  const pushToken = useCallback(
    (text: string) => {
      bufferRef.current += text;
      // 仅在流未结束时标记 typing（finish 后到的迟到 token 不重置状态）
      if (!streamFinishedRef.current) {
        setIsTyping(true);
      }
      // 定时器未运行时启动它
      if (timeoutIdRef.current === null) {
        scheduleNextTick();
      }
    },
    [scheduleNextTick],
  );

  // 标记流已结束：不 flush，让打字机继续逐字显示剩余 buffer，自然清空后停止
  const finish = useCallback(() => {
    streamFinishedRef.current = true;
    // 若 buffer 已空，立即停止；否则等 tick 自然清空后停止
    if (displayedLenRef.current >= bufferRef.current.length) {
      clearTimeout_();
      setIsTyping(false);
    }
  }, [clearTimeout_]);

  // 立即展示全部缓冲内容
  const flush = useCallback(() => {
    clearTimeout_();
    streamFinishedRef.current = true;
    const buffer = bufferRef.current;
    displayedLenRef.current = buffer.length;
    setDisplayedText(buffer);
    setIsTyping(false);
    // flush 时触发最后一次 onTick，确保 UI 同步到完整内容
    const cb = onTickRef.current;
    if (cb) cb(buffer);
  }, [clearTimeout_]);

  // 清空缓冲区与已展示文本（不触发 onTick，因为内容已清空）
  const reset = useCallback(() => {
    clearTimeout_();
    streamFinishedRef.current = false;
    bufferRef.current = '';
    displayedLenRef.current = 0;
    setDisplayedText('');
    setIsTyping(false);
  }, [clearTimeout_]);

  // 组件卸载时清理定时器
  useEffect(() => {
    return () => {
      clearTimeout_();
    };
  }, [clearTimeout_]);

  return {
    displayedText,
    pushToken,
    finish,
    flush,
    reset,
    isTyping,
  };
}

export default useTypewriter;
