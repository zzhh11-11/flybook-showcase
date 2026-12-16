import React from "react";
import { Card, Tag, Button, Popconfirm } from "antd";
import { EditOutlined, DeleteOutlined, StarOutlined } from "@ant-design/icons";
import { useTranslation } from "react-i18next";
import type { Passenger } from "../api/passenger";
import { maskIdCard, maskPhone } from "../api/passenger";
import styles from "./PassengerCard.module.css";

const TICKET_TYPE_META: Record<string, { labelKey: string; label: string; className: string }> = {
  ADULT: { labelKey: "passenger.ticketAdult", label: "成人", className: styles.tagAdult },
  CHILD: { labelKey: "passenger.ticketChild", label: "儿童", className: styles.tagChild },
  INFANT: { labelKey: "passenger.ticketInfant", label: "婴儿", className: styles.tagInfant },
};

const GENDER_META: Record<string, { labelKey: string; label: string }> = {
  MALE: { labelKey: "passenger.genderMale", label: "男" },
  FEMALE: { labelKey: "passenger.genderFemale", label: "女" },
  OTHER: { labelKey: "passenger.genderOther", label: "其他" },
};

export interface PassengerCardProps {
  passenger: Passenger;
  /** Highlighted as selected (e.g. during booking seat assignment). */
  selected?: boolean;
  /** Clickable to toggle selection. */
  clickable?: boolean;
  onSelect?: () => void;
  onEdit?: () => void;
  onDelete?: () => void;
  onSetDefault?: () => void;
  /** When true, the edit/delete/default action buttons are hidden (e.g. booking selection). */
  hideActions?: boolean;
}

/**
 * A single passenger card used in the "常用乘客" (frequently-used passengers)
 * management page. Renders the passenger's name, ticket-type tag (adult/child/
 * infant, color-coded), masked PII fields, and linked-adult info for children
 * and infants. Supports an optional selected/clickable state for booking flows.
 */
const PassengerCard: React.FC<PassengerCardProps> = ({
  passenger,
  selected = false,
  clickable = false,
  onSelect,
  onEdit,
  onDelete,
  onSetDefault,
  hideActions = false,
}) => {
  const { t } = useTranslation();
  const typeMeta = TICKET_TYPE_META[passenger.ticketType || "ADULT"] || TICKET_TYPE_META.ADULT;
  const genderMeta = passenger.gender ? GENDER_META[passenger.gender] : undefined;

  const cardClassName = [
    styles.card,
    selected ? styles.cardSelected : "",
    clickable ? styles.cardClickable : "",
  ]
    .filter(Boolean)
    .join(" ");

  return (
    <Card className={cardClassName} onClick={clickable && onSelect ? onSelect : undefined}>
      {selected && (
        <div className={styles.selectedBadge} aria-label={t("passenger.selectedTag", { defaultValue: "已选择" })}>
          ✓
        </div>
      )}

      <div className={styles.content}>
        <div className={styles.nameRow}>
          <span className={styles.nameText}>{passenger.name}</span>
          <Tag className={`${styles.ticketTypeTag} ${typeMeta.className}`}>
            {t(typeMeta.labelKey, { defaultValue: typeMeta.label })}
          </Tag>
          {passenger.isDefault && (
            <Tag color="gold" style={{ marginInlineEnd: 0 }}>
              {t("passenger.default", { defaultValue: "默认" })}
            </Tag>
          )}
        </div>

        <div className={styles.fields}>
          <div className={styles.fieldRow}>
            <span className={styles.fieldLabel}>{t("passenger.labelIdCard", { defaultValue: "证件" })}</span>
            <span className={styles.fieldValue}>{maskIdCard(passenger.idCard)}</span>
          </div>
          {passenger.phone && (
            <div className={styles.fieldRow}>
              <span className={styles.fieldLabel}>{t("passenger.labelPhone", { defaultValue: "手机" })}</span>
              <span className={styles.fieldValue}>{maskPhone(passenger.phone)}</span>
            </div>
          )}
          {passenger.email && (
            <div className={styles.fieldRow}>
              <span className={styles.fieldLabel}>{t("passenger.labelEmail", { defaultValue: "邮箱" })}</span>
              <span className={styles.fieldValue}>{passenger.email}</span>
            </div>
          )}
          {passenger.gender && (
            <div className={styles.fieldRow}>
              <span className={styles.fieldLabel}>{t("passenger.labelGender", { defaultValue: "性别" })}</span>
              <span className={styles.fieldValue}>
                {genderMeta ? t(genderMeta.labelKey, { defaultValue: genderMeta.label }) : passenger.gender}
              </span>
            </div>
          )}
          {passenger.birthDate && (
            <div className={styles.fieldRow}>
              <span className={styles.fieldLabel}>{t("passenger.labelBirth", { defaultValue: "出生" })}</span>
              <span className={styles.fieldValue}>{passenger.birthDate}</span>
            </div>
          )}
          {passenger.linkedAdultName && (
            <div className={styles.fieldRow}>
              <span className={styles.fieldLabel}>{t("passenger.linkedAdult", { defaultValue: "关联成人" })}</span>
              <span className={styles.fieldValue}>{passenger.linkedAdultName}</span>
            </div>
          )}
        </div>

        <div className={styles.actions}>
          {!hideActions && !passenger.isDefault && onSetDefault && (
            <Button
              size="small"
              type="text"
              className={styles.editBtn}
              icon={<StarOutlined />}
              onClick={(e) => {
                e.stopPropagation();
                onSetDefault();
              }}
            >
              {t("passenger.setDefault", { defaultValue: "设为默认" })}
            </Button>
          )}
          {!hideActions && (
            <Button
              size="small"
              type="text"
              className={styles.editBtn}
              icon={<EditOutlined />}
              onClick={(e) => {
                e.stopPropagation();
                onEdit?.();
              }}
            >
              {t("passenger.edit", { defaultValue: "编辑" })}
            </Button>
          )}
          {!hideActions && (
            // DEFECT D-13: 删除常用乘客是不可逆操作（且涉及个人身份信息），
            // 此前点击即直接调用删除接口，没有任何确认步骤，误触即永久丢失数据。
            // 改为 Popconfirm 二次确认；订单/收藏等同类不可逆操作都已有确认。
            <Popconfirm
              title={t("passenger.confirmDelete", { defaultValue: "确认删除" })}
              description={t("passenger.deleteConfirmDesc", {
                defaultValue: "删除后需重新添加，且不影响已出票的订单。",
              })}
              okText={t("common.confirm", { defaultValue: "确定" })}
              cancelText={t("common.cancel", { defaultValue: "取消" })}
              okButtonProps={{ danger: true }}
              onConfirm={() => onDelete?.()}
              onPopupClick={(e) => e.stopPropagation()}
            >
              <Button
                size="small"
                type="text"
                danger
                className={styles.deleteBtn}
                icon={<DeleteOutlined />}
                onClick={(e) => e.stopPropagation()}
              >
                {t("passenger.delete", { defaultValue: "删除" })}
              </Button>
            </Popconfirm>
          )}
        </div>
      </div>
    </Card>
  );
};

export default PassengerCard;
