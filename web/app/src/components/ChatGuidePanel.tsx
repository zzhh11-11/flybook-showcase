import React, { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { motion, AnimatePresence } from 'framer-motion';
import {
  SearchOutlined,
  DollarOutlined,
  SyncOutlined,
  FileSearchOutlined,
  CloseOutlined,
  LeftOutlined,
  RightOutlined,
  BulbOutlined,
} from '@ant-design/icons';
import { getRelativeDateLabels } from '../utils/datePromptUtils';
import styles from './ChatGuidePanel.module.css';

export interface ChatGuidePanelProps {
  /** Server time reference used to generate relative date labels. */
  baseDate: Date;
  /** Called when the user clicks an example prompt. */
  onSelect: (text: string) => void;
  /** Whether the panel should render at all. */
  visible?: boolean;
  /** Called when the user clicks the close control. */
  onClose?: () => void;
  /** Layout variant: inline for ChatBot, sidebar for AIServicePage right panel. */
  variant?: 'inline' | 'sidebar';
}

const panelVariants = {
  hidden: { opacity: 0, y: 12, scale: 0.98 },
  visible: {
    opacity: 1,
    y: 0,
    scale: 1,
    transition: { type: 'spring', stiffness: 350, damping: 28 },
  },
  exit: { opacity: 0, y: 8, scale: 0.98, transition: { duration: 0.2 } },
};

const contentVariants = {
  hidden: { opacity: 0, height: 0 },
  visible: {
    opacity: 1,
    height: 'auto',
    transition: { type: 'spring', stiffness: 400, damping: 30 },
  },
};

const chipContainerVariants = {
  hidden: { opacity: 0 },
  visible: {
    opacity: 1,
    transition: { staggerChildren: 0.05 },
  },
};

const chipVariants = {
  hidden: { opacity: 0, y: 8 },
  visible: { opacity: 1, y: 0 },
};

/**
 * Reusable chat guide panel that displays AI prompt examples with dynamic
 * relative dates. Supports an inline card layout and a collapsible sidebar
 * layout so it can be dropped into both ChatBot and AIServicePage.
 */
const ChatGuidePanel: React.FC<ChatGuidePanelProps> = ({
  baseDate,
  onSelect,
  visible = true,
  onClose,
  variant = 'inline',
}) => {
  const { t } = useTranslation();
  const [collapsed, setCollapsed] = useState(false);

  const labels = useMemo(() => getRelativeDateLabels(baseDate), [baseDate]);

  const examples = useMemo(
    () => [
      {
        key: 'searchFlight',
        icon: <SearchOutlined />,
        text: t('ai.promptExamples.searchFlight', { date: labels.tomorrow }),
      },
      {
        key: 'cheapTicket',
        icon: <DollarOutlined />,
        text: t('ai.promptExamples.cheapTicket', { date: labels.dayAfterTomorrow }),
      },
      {
        key: 'changeTicket',
        icon: <SyncOutlined />,
        text: t('ai.promptExamples.changeTicket', { date: labels.nextWeekDay }),
      },
      {
        key: 'queryOrder',
        icon: <FileSearchOutlined />,
        text: t('ai.promptExamples.queryOrder'),
      },
    ],
    [labels, t]
  );

  if (!visible) {
    return null;
  }

  const isSidebar = variant === 'sidebar';

  // Sidebar collapsed state renders a narrow strip with just a toggle button.
  if (isSidebar && collapsed) {
    return (
      <motion.div
        className={styles.collapsedStrip}
        initial={{ opacity: 0, x: 16 }}
        animate={{ opacity: 1, x: 0 }}
        exit={{ opacity: 0, x: 16 }}
        transition={{ type: 'spring', stiffness: 400, damping: 30 }}
      >
        <button
          type="button"
          className={styles.toggleBtn}
          onClick={() => setCollapsed(false)}
          aria-label={t('ai.promptExamples.title')}
          title={t('ai.promptExamples.title')}
        >
          <LeftOutlined />
        </button>
        <span className={styles.verticalText}>{t('ai.promptExamples.title')}</span>
      </motion.div>
    );
  }

  return (
    <AnimatePresence mode="wait">
      <motion.div
        key={isSidebar && collapsed ? 'collapsed' : 'expanded'}
        className={`${styles.panel} ${isSidebar ? styles.sidebar : styles.inline}`}
        variants={panelVariants}
        initial="hidden"
        animate="visible"
        exit="exit"
      >
        <div className={styles.header}>
          {/* 用 h2 而不是 h3：客服页的页面标题是 h1，跳级会被 axe 判为 heading-order */}
          <h2 className={styles.title}>
            <BulbOutlined style={{ color: '#4F46E5' }} />
            {t('ai.promptExamples.title')}
          </h2>
          <div style={{ display: 'flex', gap: 6 }}>
            {isSidebar && (
              <button
                type="button"
                className={styles.controlBtn}
                onClick={() => setCollapsed(true)}
                aria-label={t('ai.collapse')}
                title={t('ai.collapse')}
              >
                <RightOutlined />
              </button>
            )}
            {onClose && (
              <button
                type="button"
                className={styles.controlBtn}
                onClick={onClose}
                aria-label={t('common.close')}
                title={t('common.close')}
              >
                <CloseOutlined />
              </button>
            )}
          </div>
        </div>

        <motion.div
          className={styles.content}
          variants={contentVariants}
          initial="hidden"
          animate="visible"
        >
          {/* 侧栏变体不重复引导语：输入框下方已经常驻同一句话 */}
          {!isSidebar && <p className={styles.hint}>{t('ai.helpTip')}</p>}
          <motion.div
            className={styles.chips}
            variants={chipContainerVariants}
            initial="hidden"
            animate="visible"
          >
            {examples.map((example) => (
              <motion.button
                key={example.key}
                type="button"
                className={styles.chip}
                variants={chipVariants}
                whileHover={{ scale: 1.03, y: -2 }}
                whileTap={{ scale: 0.97 }}
                onClick={() => onSelect(example.text)}
              >
                <span aria-hidden="true">{example.icon}</span>
                <span>{example.text}</span>
              </motion.button>
            ))}
          </motion.div>
        </motion.div>
      </motion.div>
    </AnimatePresence>
  );
};

export default ChatGuidePanel;
