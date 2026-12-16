import React, { useState, useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import styles from './ScrollProgress.module.css';

const ScrollProgress: React.FC = () => {
  const { t } = useTranslation();
  const [progress, setProgress] = useState(0);

  useEffect(() => {
    const updateProgress = () => {
      const scrollTop = window.scrollY || window.pageYOffset;
      const docHeight = document.documentElement.scrollHeight - document.documentElement.clientHeight;
      const percent = docHeight > 0 ? (scrollTop / docHeight) * 100 : 0;
      setProgress(percent);
    };

    window.addEventListener('scroll', updateProgress, { passive: true });
    updateProgress();
    return () => window.removeEventListener('scroll', updateProgress);
  }, []);

  return (
    <div className={styles.progressBar} role="progressbar"
      aria-label={t('common.scrollProgress', { defaultValue: 'Page scroll progress' })}
      aria-valuenow={Math.round(progress)} aria-valuemin={0} aria-valuemax={100}>
      <div className={styles.progressFill} style={{ width: `${progress}%` }} />
    </div>
  );
};

export default ScrollProgress;
