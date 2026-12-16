import React, { useMemo } from 'react';
import { Progress } from 'antd';
import { useTranslation } from 'react-i18next';

interface Props {
  password: string;
}

type StrengthLevel = 'strong' | 'medium' | 'weak' | 'empty';

function getStrengthLevel(password: string): { level: StrengthLevel; score: number; reason: string } {
  if (!password) return { level: 'empty', score: 0, reason: '' };

  let score = 0;
  const reasons: string[] = [];

  if (password.length >= 8) score += 1;
  else reasons.push('At least 8 characters');

  if (password.length >= 12) score += 1;

  if (/[a-z]/.test(password) && /[A-Z]/.test(password)) score += 1;
  else reasons.push('Mix upper and lower case');

  if (/\d/.test(password)) score += 1;
  else reasons.push('Include numbers');

  if (/[!@#$%^&*(),.?":{}|<>]/.test(password)) score += 1;
  else reasons.push('Include special characters');

  if (score <= 1) return { level: 'weak', score: score * 25, reason: reasons[0] || 'Weak password' };
  if (score <= 3) return { level: 'medium', score: 50 + (score - 2) * 15, reason: reasons[0] || '' };
  return { level: 'strong', score: 100, reason: '' };
}

const PasswordStrengthBar: React.FC<Props> = ({ password }) => {
  const { t } = useTranslation();
  const { level, score, reason } = useMemo(() => getStrengthLevel(password), [password]);

  if (level === 'empty') return null;

  const config = {
    weak: { percent: score, status: 'exception' as const, text: t('auth.passwordWeak') },
    medium: { percent: score, status: 'active' as const, text: t('auth.passwordMedium') },
    strong: { percent: 100, status: 'success' as const, text: t('auth.passwordStrong') },
  };

  const { percent, status, text } = config[level];

  return (
    <div style={{ marginTop: 4, marginBottom: 8 }}>
      <Progress
        percent={percent}
        size="small"
        status={status}
        showInfo={false}
        strokeColor={status === 'exception' ? '#ff4d4f' : status === 'success' ? '#52c41a' : '#faad14'}
        trailColor="#f0f0f0"
      />
      <div style={{ fontSize: 12, color: status === 'exception' ? '#ff4d4f' : status === 'success' ? '#52c41a' : '#faad14' }}>
        {text}
        {reason && <span style={{ color: '#8c8c8c', marginLeft: 4 }}>({reason})</span>}
      </div>
    </div>
  );
};

export default PasswordStrengthBar;
