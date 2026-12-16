import React, { useEffect, useRef } from 'react';
import { Modal, Button, Space, Typography } from 'antd';
import { LoadingOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

const { Text } = Typography;

interface Props {
  visible: boolean;
  payForm?: string;
  orderId?: number;
  onSuccess?: () => void;
  onCancel?: () => void;
}

const PaymentSimulator: React.FC<Props> = ({ visible, payForm, onCancel }) => {
  const { t } = useTranslation();
  const iframeRef = useRef<HTMLIFrameElement>(null);

  useEffect(() => {
    if (visible && payForm && iframeRef.current) {
      const doc = iframeRef.current.contentDocument;
      if (doc) {
        doc.open();
        doc.write(payForm);
        doc.close();
      }
    }
  }, [visible, payForm]);

  if (!payForm) {
    return (
      <Modal open={visible} footer={null} closable={false} centered width={520}>
        <div style={{ textAlign: 'center', padding: '40px 20px' }}>
          <LoadingOutlined style={{ fontSize: 48, color: '#667eea' }} />
          <p style={{ marginTop: 16, fontSize: 16 }}>{t('payment.processingPayment')}</p>
          <Text type="secondary">{t('payment.connectingGateway')}</Text>
        </div>
      </Modal>
    );
  }

  return (
    <Modal
      open={visible}
      footer={
        <Space direction="vertical" style={{ width: '100%' }}>
          {/* This button used to read "取消支付" (Cancel Payment), which it cannot do: the
              backend has already scheduled the simulated gateway callback, so the order
              becomes PAID shortly after. Closing this dialog only stops the browser from
              watching -- so say that instead of implying a cancellation. */}
          <Text type="secondary" style={{ fontSize: 12 }}>
            {t('payment.simulatorCloseHint')}
          </Text>
          <Button onClick={onCancel}>{t('payment.closeDialog')}</Button>
        </Space>
      }
      closable={false}
      centered
      width={540}
      bodyStyle={{ padding: 0, height: 520 }}
      destroyOnClose
    >
      <iframe
        ref={iframeRef}
        title="Simulated Payment"
        style={{ width: '100%', height: '100%', border: 'none', borderRadius: '0 0 8px 8px' }}
        sandbox="allow-forms allow-scripts allow-same-origin"
      />
    </Modal>
  );
};

export default PaymentSimulator;
