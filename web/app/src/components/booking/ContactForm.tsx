import React, { useEffect } from 'react';
import { Form, Input } from 'antd';
import { UserOutlined, PhoneOutlined, MailOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

export interface ContactFormValues {
  contactName: string;
  contactPhone: string;
  contactEmail?: string;
}

interface ContactFormProps {
  value?: ContactFormValues;
  onChange?: (values: ContactFormValues, isValid: boolean) => void;
}

const ContactForm: React.FC<ContactFormProps> = ({ value, onChange }) => {
  const { t } = useTranslation();
  const [form] = Form.useForm();

  // 支持外部动态设值（如"使用乘客信息"按钮填充）
  useEffect(() => {
    if (value) {
      form.setFieldsValue(value);
      form.validateFields(['contactName', 'contactPhone', 'contactEmail']).then(() => {
        onChange?.(value, true);
      }).catch(() => {
        onChange?.(value, false);
      });
    }
  }, [value]);

  const handleValuesChange = (_changed: unknown, allValues: ContactFormValues) => {
    form.validateFields(['contactName', 'contactPhone', 'contactEmail']).then(() => {
      onChange?.(allValues, true);
    }).catch(() => {
      onChange?.(allValues, false);
    });
  };

  return (
    <Form form={form} layout="vertical" onValuesChange={handleValuesChange} initialValues={value}>
      <Form.Item label={t('booking.contactName', { defaultValue: '联系人姓名' })} name="contactName"
        rules={[{ required: true, message: t('booking.contactNameRequired', { defaultValue: '请输入联系人姓名' }) },
                { min: 2, max: 20, message: t('booking.contactNameLength', { defaultValue: '姓名长度 2-20 字符' }) }]}>
        <Input prefix={<UserOutlined />} placeholder={t('booking.contactNamePlaceholder', { defaultValue: '请输入联系人姓名' })} />
      </Form.Item>
      <Form.Item label={t('booking.contactPhone', { defaultValue: '联系人手机号' })} name="contactPhone"
        rules={[{ required: true, message: t('booking.contactPhoneRequired', { defaultValue: '请输入联系人手机号' }) },
                { pattern: /^1\d{10}$/, message: t('booking.contactPhonePattern', { defaultValue: '请输入正确的 11 位手机号' }) }]}>
        <Input prefix={<PhoneOutlined />} placeholder={t('booking.contactPhonePlaceholder', { defaultValue: '请输入 11 位手机号' })} maxLength={11} />
      </Form.Item>
      <Form.Item label={t('booking.contactEmail', { defaultValue: '联系人邮箱（选填）' })} name="contactEmail"
        rules={[{ type: 'email', message: t('booking.contactEmailPattern', { defaultValue: '请输入正确的邮箱地址' }) }]}>
        <Input prefix={<MailOutlined />} placeholder={t('booking.contactEmailPlaceholder', { defaultValue: '请输入邮箱（选填）' })} />
      </Form.Item>
    </Form>
  );
};

export default ContactForm;
