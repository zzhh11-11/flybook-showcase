import React from 'react';
import { Input, Button } from 'antd';
import { SafetyCertificateOutlined } from '@ant-design/icons';
import styles from './VerificationCodeInput.module.css';

interface VerificationCodeInputProps {
  /** antd Form.Item 注入的控件 id（转发给 input） */
  id?: string;
  name?: string;
  value?: string;
  onChange?: (e: React.ChangeEvent<HTMLInputElement>) => void;
  onSend: () => void;
  sending?: boolean;
  countdown: number;
  placeholder?: string;
  sendLabel: string;
  retryLabel: string;
  inputMode?: 'numeric' | 'text';
  inputClassName?: string;
  buttonClassName?: string;
  /** antd 会在 Form.Item 有 required 规则时注入该属性 */
  'aria-required'?: boolean;
  'aria-describedby'?: string;
}

/**
 * 验证码输入 + 发送按钮的组合控件。
 *
 * 为什么需要这层封装：AntD 的 Form.Item 会把 id / aria-required /
 * aria-describedby 注入到它的【直接子元素】。若直接子元素是
 * <Space.Compact>（一个 div），这些 ARIA 属性就落到了 div 上，
 * 触发 axe 的 aria-allowed-attr 违规（aria-required 不允许用于
 * role=generic），并被 Lighthouse 判为无障碍缺陷。
 *
 * 本组件把注入的属性转发到真正的 <input> 上（合法），
 * 容器 div 保持纯净，同时保留原有的紧凑输入框视觉。
 */
const VerificationCodeInput: React.FC<VerificationCodeInputProps> = ({
  id,
  name,
  value,
  onChange,
  onSend,
  sending,
  countdown,
  placeholder,
  sendLabel,
  retryLabel,
  inputMode = 'text',
  inputClassName,
  buttonClassName,
  ...rest
}) => (
  <div className={styles.row}>
    <Input
      id={id}
      name={name}
      value={value}
      onChange={onChange}
      placeholder={placeholder}
      inputMode={inputMode}
      autoComplete="one-time-code"
      prefix={<SafetyCertificateOutlined className={styles.icon} aria-hidden="true" />}
      className={inputClassName}
      {...rest}
    />
    <Button
      onClick={onSend}
      loading={sending}
      disabled={countdown > 0}
      className={buttonClassName}
    >
      {countdown > 0 ? retryLabel : sendLabel}
    </Button>
  </div>
);

export default VerificationCodeInput;
