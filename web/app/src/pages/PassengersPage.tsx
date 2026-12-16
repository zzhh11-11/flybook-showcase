import React, { useState, useEffect } from 'react';
import {
  Card,
  Button,
  Space,
  Modal,
  Form,
  Input,
  Select,
  DatePicker,
  Switch,
  message,
} from 'antd';
import {
  PlusOutlined,
  UserOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import {
  getPassengers,
  createPassenger,
  updatePassenger,
  deletePassenger,
  setDefaultPassenger,
  validateIdCard,
  validatePhone,
  extractBirthDateFromIdCard,
  extractGenderFromIdCard,
  Passenger,
  CreatePassengerRequest,
} from '../api/passenger';
import dayjs from 'dayjs';
import { logger } from '../utils/logger';
import LoadingSpinner from '../components/LoadingSpinner';
import EmptyState from '../components/EmptyState';
import PassengerCard from '../components/PassengerCard';
import { useDocumentTitle } from '../hooks/useDocumentTitle';
import styles from './PassengersPage.module.css';

const { Option } = Select;

const PassengersPage: React.FC = () => {
  const { t } = useTranslation();
  useDocumentTitle('passenger.pageTitle', '常用乘机人 - FlyBook');
  const [loading, setLoading] = useState(false);
  const [passengers, setPassengers] = useState<Passenger[]>([]);
  const [modalVisible, setModalVisible] = useState(false);
  const [editingPassenger, setEditingPassenger] = useState<Passenger | null>(null);
  const [form] = Form.useForm();
  const [autoFillEnabled, setAutoFillEnabled] = useState(true);

  useEffect(() => {
    fetchPassengers();
  }, []);

  const fetchPassengers = async () => {
    setLoading(true);
    try {
      const response = await getPassengers();
      if (response.code === 200 && response.data) {
        setPassengers(response.data);
      }
    } catch (error: unknown) {
      logger.error('Failed to fetch passengers', error instanceof Error ? error : undefined);
      const err = error as { response?: { data?: { message?: string } } } | null | undefined;
      const backendMsg = err?.response?.data?.message;
      message.error(backendMsg || t('passenger.fetchFailed'));
    } finally {
      setLoading(false);
    }
  };

  const handleAdd = () => {
    setEditingPassenger(null);
    form.resetFields();
    setModalVisible(true);
  };

  const handleEdit = (passenger: Passenger) => {
    setEditingPassenger(passenger);
    form.setFieldsValue({
      ...passenger,
      ticketType: passenger.ticketType || 'ADULT',
      linkedAdultId: passenger.linkedAdultId,
      birthDate: passenger.birthDate ? dayjs(passenger.birthDate) : undefined,
      passportExpiry: passenger.passportExpiry ? dayjs(passenger.passportExpiry) : undefined,
    });
    setModalVisible(true);
  };

  const handleDelete = async (id: number) => {
    try {
      const response = await deletePassenger(id);
      if (response.code === 200) {
        message.success(t('passenger.deleteSuccess'));
        fetchPassengers();
      } else {
        message.error(response.message || t('passenger.deleteFailed'));
      }
    } catch (error: unknown) {
      logger.error('Failed to delete passenger', error instanceof Error ? error : undefined);
      const err = error as { response?: { data?: { message?: string } } } | null | undefined;
      const backendMsg = err?.response?.data?.message;
      message.error(backendMsg || t('passenger.deleteFailed'));
    }
  };

  const handleSetDefault = async (id: number) => {
    try {
      const response = await setDefaultPassenger(id);
      if (response.code === 200) {
        message.success(t('passenger.setDefaultSuccess'));
        fetchPassengers();
      } else {
        message.error(response.message || t('passenger.setDefaultFailed'));
      }
    } catch (error: unknown) {
      logger.error('Failed to set default passenger', error instanceof Error ? error : undefined);
      const err = error as { response?: { data?: { message?: string } } } | null | undefined;
      const backendMsg = err?.response?.data?.message;
      message.error(backendMsg || t('passenger.setDefaultFailed'));
    }
  };

  const handleIdCardChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    if (!autoFillEnabled) return;

    const idCard = e.target.value;
    if (idCard.length === 15 || idCard.length === 18) {
      const birthDate = extractBirthDateFromIdCard(idCard);
      const gender = extractGenderFromIdCard(idCard);

      if (birthDate) {
        form.setFieldValue('birthDate', dayjs(birthDate));
      }
      if (gender) {
        form.setFieldValue('gender', gender);
      }
    }
  };

  const handleSubmit = async () => {
    const snapshot = form.getFieldsValue(true);
    try {
      const values = await form.validateFields();
      const data: CreatePassengerRequest = {
        name: values.name,
        idCard: values.idCard,
        phone: values.phone,
        email: values.email,
        birthDate: values.birthDate?.format('YYYY-MM-DD'),
        gender: values.gender,
        nationality: values.nationality,
        passportNo: values.passportNo,
        passportExpiry: values.passportExpiry?.format('YYYY-MM-DD'),
        isDefault: values.isDefault,
        ticketType: values.ticketType,
        // Only CHILD/INFANT passengers carry a linked adult
        linkedAdultId: values.ticketType === 'ADULT' ? undefined : values.linkedAdultId,
      };

      // Validate ID card
      const idCardValidation = validateIdCard(values.idCard, values.ticketType);
      if (!idCardValidation.valid) {
        message.error(idCardValidation.errorKey
          ? t(idCardValidation.errorKey, { defaultValue: idCardValidation.error })
          : idCardValidation.error);
        return;
      }

      // Validate phone if provided
      if (values.phone) {
        const phoneValidation = validatePhone(values.phone);
        if (!phoneValidation.valid) {
          message.error(phoneValidation.errorKey
            ? t(phoneValidation.errorKey, { defaultValue: phoneValidation.error })
            : phoneValidation.error);
          return;
        }
      }

      let response;
      if (editingPassenger) {
        response = await updatePassenger(editingPassenger.id, data);
      } else {
        response = await createPassenger(data);
      }

      if (response.code === 200) {
        message.success(editingPassenger ? t('passenger.updateSuccess') : t('passenger.createSuccess'));
        setModalVisible(false);
        fetchPassengers();
      } else {
        message.error(response.message || t('passenger.operationFailed'));
      }
    } catch (error: unknown) {
      logger.error('Form validation failed', error instanceof Error ? error : undefined);
      const err = error as { response?: { data?: { message?: string } } } | null | undefined;
      const backendMsg = err?.response?.data?.message;
      message.error(backendMsg || t('passenger.operationFailed'));
      // Preserve user input so a rejected submission does not clear the form.
      form.setFieldsValue(snapshot);
    }
  };

  return (
    <div className={`${styles.page} passengers-page`}>
      <div className={styles.pageHeader}>
        <div className={styles.pageHeaderText}>
          <span className={styles.kicker}>{t('passenger.pageSubtitle', { defaultValue: '常用乘机人' })}</span>
          <h1 className={styles.pageTitle}>{t('passenger.title')}</h1>
          <p className={styles.subtitle}>
            {t('passenger.pageSubtitle2', { defaultValue: '使用常用信息一键填充购票表单，下单更快' })}
          </p>
        </div>
        <Button type="primary" icon={<PlusOutlined />} onClick={handleAdd}>
          {t('passenger.addPassenger')}
        </Button>
      </div>

      <Card
        className={styles.mainCard}
      >
        {loading ? (
          <LoadingSpinner tip={t('common.loading')} />
        ) : passengers.length === 0 ? (
          <EmptyState
            icon={<UserOutlined />}
            title={t('passenger.emptyTitle')}
            description={t('passenger.emptyDesc')}
            actionText={t('passenger.addPassenger')}
            onAction={handleAdd}
          />
        ) : (
          <div className={styles.grid}>
            {passengers.map((p) => (
              <PassengerCard
                key={p.id}
                passenger={p}
                onEdit={() => handleEdit(p)}
                onDelete={() => handleDelete(p.id)}
                onSetDefault={() => handleSetDefault(p.id)}
              />
            ))}
          </div>
        )}
      </Card>

      <Modal
        title={editingPassenger ? t('passenger.editPassenger') : t('passenger.addPassenger')}
        open={modalVisible}
        onOk={handleSubmit}
        onCancel={() => setModalVisible(false)}
        okText={t('common.save')}
        cancelText={t('common.cancel')}
        width={560}
        destroyOnClose
      >
        <Form
          form={form}
          layout="vertical"
        initialValues={{
          gender: 'OTHER',
          nationality: t('passenger.defaultNationality'),
          isDefault: false,
          ticketType: 'ADULT',
        }}
        >
          <Form.Item
            name="name"
            label={t('passenger.name')}
            rules={[{ required: true, message: t('passenger.nameRequired') }]}
          >
            <Input placeholder={t('passenger.namePlaceholder')} maxLength={50} />
          </Form.Item>

          <Form.Item
            name="idCard"
            label={t('passenger.idCard')}
            rules={[{ required: true, message: t('passenger.idCardRequired') }]}
            extra={
              <Space>
                <Switch
                  size="small"
                  checked={autoFillEnabled}
                  onChange={setAutoFillEnabled}
                />
                <span style={{ color: '#9ca3af', fontSize: 12 }}>{t('passenger.autoFillHint')}</span>
              </Space>
            }
          >
            <Input
              placeholder={t('passenger.idCardPlaceholder')}
              maxLength={18}
              onChange={handleIdCardChange}
            />
          </Form.Item>

          <Form.Item
            name="ticketType"
            label={t('passenger.ticketType')}
            rules={[{ required: true, message: t('passenger.ticketTypeRequired') }]}
          >
            <Select>
              <Option value="ADULT">{t('passenger.adult')}</Option>
              <Option value="CHILD">{t('passenger.child')}</Option>
              <Option value="INFANT">{t('passenger.infant')}</Option>
            </Select>
          </Form.Item>

          <Form.Item
            noStyle
            shouldUpdate={(prev, cur) => prev.ticketType !== cur.ticketType}
          >
            {({ getFieldValue }) => {
              const ticketType = getFieldValue('ticketType');
              if (ticketType !== 'CHILD' && ticketType !== 'INFANT') {
                return null;
              }
              const adultOptions = passengers.filter(
                (p) => (p.ticketType === 'ADULT' || !p.ticketType) && p.id !== editingPassenger?.id
              );
              return (
                <Form.Item
                  name="linkedAdultId"
                  label={t('passenger.linkedAdult')}
                  rules={[{ required: true, message: t('passenger.linkedAdultRequired') }]}
                >
                  <Select placeholder={t('passenger.linkedAdultPlaceholder')}>
                    {adultOptions.map((p) => (
                      <Option key={p.id} value={p.id}>
                        {p.name}{t('passenger.adultSuffix', { defaultValue: '（成人）' })}
                      </Option>
                    ))}
                  </Select>
                </Form.Item>
              );
            }}
          </Form.Item>

          <Form.Item name="phone" label={t('passenger.phone')}>
            <Input placeholder={t('passenger.phonePlaceholder')} maxLength={11} />
          </Form.Item>

          <Form.Item name="email" label={t('passenger.email')}>
            <Input placeholder={t('passenger.emailPlaceholder')} />
          </Form.Item>

          <Space style={{ width: '100%' }} size="middle">
            <Form.Item name="gender" label={t('passenger.gender')} style={{ flex: 1 }}>
              <Select>
                <Option value="MALE">{t('passenger.male')}</Option>
                <Option value="FEMALE">{t('passenger.female')}</Option>
                <Option value="OTHER">{t('passenger.other')}</Option>
              </Select>
            </Form.Item>

            <Form.Item name="birthDate" label={t('passenger.birthDate')} style={{ flex: 1 }}>
              <DatePicker
                style={{ width: '100%' }}
                placeholder={t('passenger.birthDatePlaceholder')}
                disabledDate={(current) => current && current > dayjs().endOf('day')}
              />
            </Form.Item>
          </Space>

          <Form.Item name="nationality" label={t('passenger.nationality')}>
            <Input placeholder={t('passenger.nationalityPlaceholder')} />
          </Form.Item>

          <Form.Item name="passportNo" label={t('passenger.passportNo')}>
            <Input placeholder={t('passenger.passportNoPlaceholder')} />
          </Form.Item>

          <Form.Item name="passportExpiry" label={t('passenger.passportExpiry')}>
            <DatePicker
              style={{ width: '100%' }}
              placeholder={t('passenger.passportExpiryPlaceholder')}
              disabledDate={(current) => current && current < dayjs().startOf('day')}
            />
          </Form.Item>

          <Form.Item
            name="isDefault"
            valuePropName="checked"
            extra={t('passenger.defaultHint')}
          >
            <Switch checkedChildren={t('passenger.default')} unCheckedChildren={t('passenger.notDefault')} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
};

export default PassengersPage;
