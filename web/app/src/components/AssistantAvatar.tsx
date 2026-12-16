import React from 'react';
import { useTranslation } from 'react-i18next';

interface AssistantAvatarProps {
  size?: number;
  className?: string;
}

const AssistantAvatar: React.FC<AssistantAvatarProps> = ({ size = 32, className }) => {
  const { t } = useTranslation();
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 64 64"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      className={className}
      role="img"
      aria-label={t('ai.assistantAriaLabel', { defaultValue: '航班助手' })}
    >
      {/* Background circle */}
      <circle cx="32" cy="32" r="32" fill="#EEF2FF" />

      {/* Airplane wings (behind robot head) */}
      <path d="M9 34 L20 29 L20 39 Z" fill="#4F46E5" />
      <path d="M55 34 L44 29 L44 39 Z" fill="#4F46E5" />

      {/* Antenna mast */}
      <line x1="32" y1="22" x2="32" y2="14" stroke="#4F46E5" strokeWidth="2" strokeLinecap="round" />

      {/* Propeller */}
      <ellipse cx="32" cy="13" rx="7" ry="2" fill="#6366F1" />
      <circle cx="32" cy="13" r="1.5" fill="#4F46E5" />

      {/* Robot head */}
      <rect x="20" y="22" width="24" height="24" rx="7" fill="#ffffff" stroke="#4F46E5" strokeWidth="2.5" />

      {/* Eyes */}
      <circle cx="27" cy="32" r="2.2" fill="#4F46E5" />
      <circle cx="37" cy="32" r="2.2" fill="#4F46E5" />

      {/* Smile */}
      <path d="M27 38 Q32 41 37 38" stroke="#4F46E5" strokeWidth="2" strokeLinecap="round" fill="none" />
    </svg>
  );
};

export default AssistantAvatar;
