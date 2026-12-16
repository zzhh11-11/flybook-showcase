import React, { useState, useEffect } from 'react';
import { VerticalAlignTopOutlined } from '@ant-design/icons';
import styles from './BackToTop.module.css';

const BackToTop: React.FC = () => {
  const [visible, setVisible] = useState(false);

  useEffect(() => {
    const handleScroll = () => {
      setVisible(window.scrollY > 300);
    };
    window.addEventListener('scroll', handleScroll, { passive: true });
    return () => window.removeEventListener('scroll', handleScroll);
  }, []);

  const scrollToTop = () => {
    window.scrollTo({ top: 0, behavior: 'smooth' });
  };

  return (
    <button
      type="button"
      tabIndex={visible ? 0 : -1}
      aria-hidden={!visible}
      className={`${styles.backToTop} ${visible ? styles.backToTopVisible : ''}`}
      onClick={scrollToTop}
      aria-label="Back to top"
      title="Back to top"
    >
      <VerticalAlignTopOutlined />
    </button>
  );
};

export default BackToTop;
