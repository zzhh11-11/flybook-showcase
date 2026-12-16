import React, { useState, useCallback } from 'react';
import { Avatar, Upload, Modal, message, Button, Space, Progress, Tooltip } from 'antd';
import { CameraOutlined, UserOutlined, InboxOutlined, ReloadOutlined } from '@ant-design/icons';
import { motion, AnimatePresence } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import client from '../api/client';
import type { Result } from '../types';
import styles from './AvatarUpload.module.css';

interface AvatarUploadProps {
  avatarUrl?: string | null;
  username?: string;
  size?: number;
  onUploaded?: (url: string) => void;
}

const MAX_SIZE = 10 * 1024 * 1024;

const AvatarUpload: React.FC<AvatarUploadProps> = ({
  avatarUrl,
  username,
  size = 80,
  onUploaded,
}) => {
  const { t } = useTranslation();
  const [previewOpen, setPreviewOpen] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [progress, setProgress] = useState(0);
  const [currentUrl, setCurrentUrl] = useState(avatarUrl);
  const [localPreview, setLocalPreview] = useState<string | null>(null);
  const [lastFailedFile, setLastFailedFile] = useState<File | null>(null);
  const [isDragging, setIsDragging] = useState(false);

  React.useEffect(() => {
    setCurrentUrl(avatarUrl);
  }, [avatarUrl]);

  // Clean up object URLs to avoid memory leaks
  React.useEffect(() => {
    return () => {
      if (localPreview) URL.revokeObjectURL(localPreview);
    };
  }, [localPreview]);

  const validateMagicNumbers = async (file: File): Promise<string | null> => {
    return new Promise((resolve) => {
      const reader = new FileReader();
      reader.onloadend = () => {
        const arr = new Uint8Array(reader.result as ArrayBuffer);
        if (arr.length < 3) {
          resolve(t('profile.avatar.imageOnly'));
          return;
        }
        // JPEG: FF D8 FF
        const isJpeg = arr[0] === 0xff && arr[1] === 0xd8 && arr[2] === 0xff;
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        const isPng =
          arr.length >= 8 &&
          arr[0] === 0x89 &&
          arr[1] === 0x50 &&
          arr[2] === 0x4e &&
          arr[3] === 0x47 &&
          arr[4] === 0x0d &&
          arr[5] === 0x0a &&
          arr[6] === 0x1a &&
          arr[7] === 0x0a;
        // GIF: GIF87a or GIF89a
        const isGif =
          arr.length >= 6 &&
          arr[0] === 0x47 &&
          arr[1] === 0x49 &&
          arr[2] === 0x46 &&
          arr[3] === 0x38 &&
          (arr[4] === 0x37 || arr[4] === 0x39) &&
          arr[5] === 0x61;
        // WebP: RIFF....WEBP
        const isWebp =
          arr.length >= 12 &&
          arr[0] === 0x52 &&
          arr[1] === 0x49 &&
          arr[2] === 0x46 &&
          arr[3] === 0x46 &&
          arr[8] === 0x57 &&
          arr[9] === 0x45 &&
          arr[10] === 0x42 &&
          arr[11] === 0x50;

        if (!isJpeg && !isPng && !isGif && !isWebp) {
          resolve(t('profile.avatar.imageOnly'));
        } else {
          resolve(null);
        }
      };
      reader.onerror = () => resolve(t('profile.avatar.imageOnly'));
      reader.readAsArrayBuffer(file.slice(0, 12));
    });
  };

  const validateFile = async (file: File): Promise<string | null> => {
    if (file.size > MAX_SIZE) return t('profile.avatar.sizeLimit');
    return validateMagicNumbers(file);
  };

  const handleFileInternal = useCallback(async (file: File, isRetry = false) => {
    const error = await validateFile(file);
    if (error) {
      message.error(error);
      return;
    }

    // Generate local preview immediately for instant feedback
    if (localPreview) URL.revokeObjectURL(localPreview);
    const objectUrl = URL.createObjectURL(file);
    setLocalPreview(objectUrl);

    setUploading(true);
    setProgress(0);
    try {
      const formData = new FormData();
      formData.append('file', file);

      const res = await client.post<Result<{ url: string }>>('/api/user/avatar', formData, {
        headers: { 'Content-Type': 'multipart/form-data' },
        onUploadProgress: (event) => {
          if (event.total) {
            setProgress(Math.round((event.loaded / event.total) * 100));
          }
        },
      });

      if (res.data.code === 200 && res.data.data?.url) {
        const displayUrl = res.data.data.url + '?t=' + Date.now();
        setCurrentUrl(displayUrl);
        setLastFailedFile(null);
        onUploaded?.(res.data.data.url);
        message.success(t('profile.avatar.uploadSuccess'));
        if (localPreview) {
          URL.revokeObjectURL(localPreview);
          setLocalPreview(null);
        }
      } else {
        setLastFailedFile(file);
        message.error(res.data.message || t('profile.avatar.uploadFailed'));
      }
    } catch {
      setLastFailedFile(file);
      if (!isRetry) {
        message.error(t('profile.avatar.uploadFailed'));
      }
    } finally {
      setUploading(false);
    }
  }, [localPreview, onUploaded, t]);

  const handleBeforeUpload = (file: File) => {
    void handleFileInternal(file);
    return false; // prevent default upload
  };

  const handleRetry = () => {
    if (lastFailedFile) {
      void handleFileInternal(lastFailedFile, true);
    }
  };

  const handleDrop = (e: React.DragEvent<HTMLDivElement>) => {
    e.preventDefault();
    setIsDragging(false);
    const file = e.dataTransfer.files?.[0];
    if (file) {
      void handleFileInternal(file);
    }
  };

  const displayUrl = localPreview || currentUrl;

  return (
    <div className={styles.wrap}>
      <div className={styles.avatarWrap}>
        <AnimatePresence mode="wait">
          <motion.div
            key={displayUrl || 'empty'}
            initial={{ opacity: 0, scale: 0.9 }}
            animate={{ opacity: 1, scale: 1 }}
            exit={{ opacity: 0, scale: 0.9 }}
            transition={{ duration: 0.2 }}
          >
            <Avatar
              src={displayUrl}
              size={size}
              icon={<UserOutlined />}
              className={styles.avatar}
              onClick={() => displayUrl && setPreviewOpen(true)}
              alt={username || 'avatar'}
            />
          </motion.div>
        </AnimatePresence>

        <Upload
          showUploadList={false}
          accept="image/*"
          beforeUpload={handleBeforeUpload}
          disabled={uploading}
        >
          <Button
            type="primary"
            shape="circle"
            icon={<CameraOutlined />}
            size="small"
            loading={uploading}
            className={styles.editBtn}
            aria-label={t('profile.avatar.change')}
          />
        </Upload>

        {uploading && (
          <div className={styles.progressOverlay}>
            <Progress type="circle" percent={progress} size={size - 16} strokeColor="#4F46E5" />
          </div>
        )}
      </div>

      {username && (
        <div className={styles.hint}>
          <span>{username}</span>
        </div>
      )}

      {/* Drag-and-drop zone */}
      <div
        className={`${styles.dropZone} ${isDragging ? styles.dropZoneActive : ''}`}
        onDragOver={(e) => {
          e.preventDefault();
          setIsDragging(true);
        }}
        onDragLeave={() => setIsDragging(false)}
        onDrop={handleDrop}
        role="button"
        tabIndex={0}
        aria-label={t('profile.avatar.dragHint')}
      >
        <InboxOutlined style={{ fontSize: 24, color: '#9CA3AF' }} />
        <span className={styles.dropHint}>{t('profile.avatar.dragHint')}</span>
      </div>

      {lastFailedFile && (
        <div className={styles.retryRow}>
          <Button size="small" icon={<ReloadOutlined />} onClick={handleRetry}>
            {t('profile.avatar.uploadFailed')} - {t('common.retry')}
          </Button>
        </div>
      )}

      <Modal
        open={previewOpen}
        footer={null}
        onCancel={() => setPreviewOpen(false)}
        centered
        width={400}
      >
        <div style={{ textAlign: 'center', padding: '16px 0' }}>
          {currentUrl && (
            <img
              src={currentUrl}
              alt="Avatar preview"
              loading="lazy"
              decoding="async"
              style={{ maxWidth: '100%', maxHeight: 400, borderRadius: 8 }}
            />
          )}
          <Space style={{ marginTop: 16 }}>
            <Upload
              showUploadList={false}
              accept="image/*"
              beforeUpload={handleBeforeUpload}
              disabled={uploading}
            >
              <Tooltip title={uploading ? t('profile.avatar.uploading') : t('profile.avatar.change')}>
                <Button type="primary" icon={<CameraOutlined />} loading={uploading}>
                  {t('profile.avatar.change')}
                </Button>
              </Tooltip>
            </Upload>
            <Button onClick={() => setPreviewOpen(false)}>{t('profile.avatar.cancel')}</Button>
          </Space>
        </div>
      </Modal>
    </div>
  );
};

export default AvatarUpload;
