import React from "react";
import { Modal, List, Button, Tag, Typography, Empty, message } from "antd";
import { CheckOutlined, CheckCircleOutlined } from "@ant-design/icons";
import { useTranslation } from "react-i18next";
import dayjs from "dayjs";
import client from "../api/client";
import type { NotificationItem } from "../types";
import { logger } from "../utils/logger";

const { Text } = Typography;

interface NotificationModalProps {
  open: boolean;
  onClose: () => void;
  notifications: NotificationItem[];
  setUnreadCount: React.Dispatch<React.SetStateAction<number>>;
  setNotifications: React.Dispatch<React.SetStateAction<NotificationItem[]>>;
}

const typeColorMap: Record<string, string> = {
  DELAY: "orange",
  CANCEL: "red",
  SYSTEM: "blue",
};

const typeLabelKey: Record<string, string> = {
  DELAY: "notification.delay",
  CANCEL: "notification.cancel",
  SYSTEM: "notification.system",
};

const NotificationModal: React.FC<NotificationModalProps> = ({
  open,
  onClose,
  notifications,
  setUnreadCount,
  setNotifications,
}) => {
  const { t } = useTranslation();

  const handleMarkRead = async (id: number) => {
    try {
      const res = await client.put(`/api/notifications/${id}/read`);
      if (res.data.code === 200) {
        setNotifications((prev) =>
          prev.map((n) => (n.id === id ? { ...n, isRead: true } : n))
        );
        setUnreadCount((prev) => Math.max(0, prev - 1));
      } else {
        message.error(res.data.message || t("notification.markReadFailed"));
      }
    } catch (err) {
      logger.error("Failed to mark notification as read", err instanceof Error ? err : undefined);
      message.error(t("notification.markReadFailed"));
    }
  };

  const handleMarkAllRead = async () => {
    if (!notifications.some((n) => !n.isRead)) return;
    try {
      const res = await client.put("/api/notifications/read-all");
      if (res.data.code === 200) {
        setNotifications((prev) => prev.map((n) => ({ ...n, isRead: true })));
        setUnreadCount(0);
      } else {
        message.error(res.data.message || t("notification.markReadFailed"));
      }
    } catch (err) {
      logger.error("Failed to mark all notifications as read", err instanceof Error ? err : undefined);
      message.error(t("notification.markReadFailed"));
    }
  };

  const hasUnread = notifications.some((n) => !n.isRead);

  return (
    <Modal
      open={open}
      onCancel={onClose}
      footer={null}
      title={
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", paddingRight: 28 }}>
          <span>{t("notification.center")}</span>
          <Button
            type="link"
            size="small"
            icon={<CheckCircleOutlined />}
            disabled={!hasUnread}
            onClick={handleMarkAllRead}
          >
            {t("notification.markAllRead")}
          </Button>
        </div>
      }
    >
      {notifications.length === 0 ? (
        <Empty description={t("notification.noNotifications")} style={{ padding: "32px 0" }} />
      ) : (
        <List
          dataSource={notifications}
          renderItem={(item) => {
            const typeKey = typeLabelKey[item.type] || "notification.system";
            return (
              <List.Item
                style={{ alignItems: "flex-start", cursor: !item.isRead ? "pointer" : "default" }}
                onClick={() => !item.isRead && handleMarkRead(item.id)}
                actions={[
                  !item.isRead ? (
                    <Button
                      key="mark"
                      type="link"
                      size="small"
                      icon={<CheckOutlined />}
                      onClick={(e) => {
                        e.stopPropagation();
                        handleMarkRead(item.id);
                      }}
                    >
                      {t("notification.markRead", { defaultValue: "标记已读" })}
                    </Button>
                  ) : null,
                ].filter(Boolean)}
              >
                <List.Item.Meta
                  title={
                    <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                      <Tag color={typeColorMap[item.type] || "default"}>
                        {t(typeKey)}
                      </Tag>
                      <Text strong={!item.isRead}>{item.title}</Text>
                      {!item.isRead && <Tag color="red" style={{ marginLeft: 4 }}>new</Tag>}
                    </div>
                  }
                  description={
                    <div>
                      {item.content && <Text type="secondary">{item.content}</Text>}
                      <div>
                        <Text type="secondary" style={{ fontSize: 12 }}>
                          {dayjs(item.createdAt).format("YYYY-MM-DD HH:mm")}
                        </Text>
                      </div>
                    </div>
                  }
                />
              </List.Item>
            );
          }}
        />
      )}
    </Modal>
  );
};

export default NotificationModal;
