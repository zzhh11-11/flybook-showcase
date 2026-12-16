import React from 'react';
import styles from './LoadingSpinner.module.css';

interface LoadingSpinnerProps {
  tip?: string;
  fullscreen?: boolean;
}

const LoadingSpinner: React.FC<LoadingSpinnerProps> = ({ tip, fullscreen = false }) => (
  <div className={`${styles.container} ${fullscreen ? styles.fullscreen : ''}`} role="status" aria-live="polite" aria-busy="true">
    <div className={styles.spinner} aria-hidden="true" />
    {tip && <span className={styles.tip}>{tip}</span>}
  </div>
);

export default LoadingSpinner;
