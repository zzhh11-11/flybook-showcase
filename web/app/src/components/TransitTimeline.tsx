import React from "react";
import { Tag, Typography, Button } from "antd";
import { RightOutlined, SendOutlined, SwapOutlined, WalletOutlined, HistoryOutlined, ThunderboltOutlined } from "@ant-design/icons";
import { useTranslation } from "react-i18next";
import { useNavigate } from "react-router-dom";
import dayjs from "dayjs";
import { motion } from "framer-motion";
import type { TransitV2Result } from "../api/flights";
import { motionVariants, colors } from "../theme";
import { useEntityLocalization } from "../hooks/useEntityLocalization";
import styles from "./TransitTimeline.module.css";

const { Text } = Typography;

type TransitTimelineProps = Partial<TransitV2Result>;

function shortAirport(name?: string): string {
  if (!name) return "";
  return name.replace(/国际机场|International Airport|机场|Airport/gi, "").trim();
}

function formatDuration(minutes?: number): string {
  if (minutes == null || minutes < 0) return "--";
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return h > 0 ? `${h}h${m}m` : `${m}m`;
}

const SegmentBlock: React.FC<{ segment: TransitV2Result["segments"][number] }> = ({ segment: rawSegment }) => {
  const { localize } = useEntityLocalization();
  const segment = localize(rawSegment);
  const depTime = dayjs(segment.departureTime);
  const arrTime = dayjs(segment.arrivalTime);
  return (
    <div className={styles.segmentBlock}>
      <div className={styles.segmentTime}>
        <span className={styles.timeText}>{depTime.isValid() ? depTime.format("HH:mm") : "--:--"}</span>
      </div>
      <div className={styles.segmentLine} style={{ background: colors.primary }} />
      <div className={styles.segmentInfo}>
        <Text className={styles.segmentCity}>{segment.departureCity}</Text>
        <Text className={styles.segmentDuration}>{shortAirport(segment.departureAirportName)}</Text>
        <Text className={styles.segmentDuration}>{segment.airlineName} {segment.flightNo}</Text>
      </div>
      <div className={styles.segmentTime} style={{ marginTop: 8 }}>
        <span className={styles.timeText}>{arrTime.isValid() ? arrTime.format("HH:mm") : "--:--"}</span>
      </div>
      <div className={styles.segmentInfo}>
        <Text className={styles.segmentCity}>{segment.arrivalCity}</Text>
        <Text className={styles.segmentDuration}>{shortAirport(segment.arrivalAirportName)}</Text>
      </div>
    </div>
  );
};

const LayoverBlock: React.FC<{ minutes?: number; airport?: string; city?: string }> = ({ minutes, airport, city }) => {
  const { t } = useTranslation();
  return (
    <div className={styles.layoverBlock}>
      <div className={styles.layoverCircle} style={{ borderColor: colors.warning }}>
        <SwapOutlined style={{ color: colors.warning, fontSize: 14 }} />
      </div>
      <div className={styles.layoverLine} style={{ background: colors.warning }} />
      <div className={styles.layoverInfo}>
        <Text className={styles.layoverLabel}>{t("transit.layover")}</Text>
        <Text className={styles.layoverDuration}>{formatDuration(minutes)}</Text>
        <Text className={styles.layoverAirport}>{city || airport ? `${city || ""} ${airport || ""}`.trim() : ""}</Text>
      </div>
    </div>
  );
};

const TransitTimeline: React.FC<TransitTimelineProps> = ({
  segments,
  totalDurationMinutes,
  connectionMinutes,
  totalPrice,
  transitCity,
  transitAirport,
  directPrice,
  priceDifference,
  isCheaperThanDirect,
  hasDirectFlight,
  luggageInfo,
}) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { cityName, airportName } = useEntityLocalization();

  if (!segments || segments.length === 0) {
    return null;
  }

  const first = segments[0];
  const connectCode = segments.length >= 2 ? segments[0].arrivalAirportCode : undefined;
  const layoverCity = cityName(transitCity);
  const layoverAirport = airportName(connectCode, transitAirport);
  const priceDiff = priceDifference ?? (directPrice != null && totalPrice != null ? totalPrice - directPrice : null);
  const cheaper = isCheaperThanDirect ?? (priceDiff != null && priceDiff < 0);

  const handleBook = () => {
    // 跳转至第一段航班详情页作为预订入口
    if (first?.id) {
      navigate(`/flight/${first.id}`);
    }
  };

  return (
    <motion.div variants={motionVariants.slideUp} initial="initial" animate="animate" className={styles.timeline}>
      <div className={styles.header}>
        <Tag color="processing" className={styles.transitBadge}>
          <SendOutlined style={{ marginRight: 4 }} />
          {t("transit.label")}
        </Tag>
        {(transitCity || transitAirport) && (
          <span className={styles.transitCity}>
            {t("transit.transitCityLabel")}: {layoverCity || layoverAirport}
          </span>
        )}
      </div>

      <div className={styles.timelineRow}>
        {segments.map((segment, idx) => (
          <React.Fragment key={`${segment.id}-${idx}`}>
            <SegmentBlock segment={segment} />
            {idx < segments.length - 1 && (
              <div className={styles.arrowConnector}>
                <RightOutlined className={styles.arrowIcon} />
              </div>
            )}
          </React.Fragment>
        ))}
        {segments.length === 2 && (
          <LayoverBlock minutes={connectionMinutes} airport={layoverAirport} city={layoverCity} />
        )}
      </div>

      <div className={styles.footer}>
        <div className={styles.footerLeft}>
          <div className={styles.footerStat}>
            <HistoryOutlined className={styles.footerIcon} />
            <Text className={styles.footerLabel}>{t("transit.totalDuration")}:</Text>
            <Text className={styles.footerValue}>{formatDuration(totalDurationMinutes)}</Text>
          </div>
          <div className={styles.footerStat}>
            <WalletOutlined className={styles.footerIcon} />
            <Text className={styles.footerLabel}>{t("transit.totalPrice")}:</Text>
            <Text className={styles.priceValue}>¥{totalPrice}</Text>
          </div>
          {directPrice != null && (
            <div className={styles.footerStat}>
              <ThunderboltOutlined className={styles.footerIcon} />
              <Text className={styles.footerLabel}>{t("transit.directPrice")}:</Text>
              <Text className={styles.footerValue}>¥{directPrice}</Text>
              {priceDiff != null && priceDiff !== 0 && (
                <Tag color={cheaper ? "success" : "warning"} className={styles.luggageTag}>
                  {cheaper
                    ? t("transit.cheaperThanDirect", { amount: Math.abs(priceDiff) })
                    : t("transit.moreExpensiveThanDirect", { amount: Math.abs(priceDiff) })}
                </Tag>
              )}
            </div>
          )}
          {!hasDirectFlight && (
            <div className={styles.footerStat}>
              <Text className={styles.directPriceRef}>{t("transit.noDirectFlight")}</Text>
            </div>
          )}
          {luggageInfo && (
            <div className={styles.footerStat}>
              <Text className={styles.footerLabel}>{t("transit.luggageThroughCheck")}:</Text>
              <Tag color={luggageInfo.throughCheck ? "success" : "default"} className={styles.luggageTag}>
                {luggageInfo.throughCheck
                  ? t("transit.luggageThroughCheckYes")
                  : luggageInfo.type === "UNCERTAIN"
                    ? t("transit.luggageThroughCheckUncertain")
                    : t("transit.luggageThroughCheckNo")}
              </Tag>
            </div>
          )}
        </div>
        <div className={styles.footerRight}>
          <Button type="primary" icon={<RightOutlined />} onClick={handleBook}>
            {t("flight.book")}
          </Button>
        </div>
      </div>
    </motion.div>
  );
};

export default React.memo(TransitTimeline);
