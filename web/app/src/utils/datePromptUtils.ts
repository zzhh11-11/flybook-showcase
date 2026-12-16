import dayjs from "dayjs";
import "dayjs/locale/zh-cn";
import "dayjs/locale/en";
import i18n from "../i18n";

export interface RelativeDateLabels {
  tomorrow: string;
  dayAfterTomorrow: string;
  nextWeekDay: string;
  formatted: string;
}

function getLocale(): "zh-cn" | "en" {
  return i18n.language?.startsWith("en") ? "en" : "zh-cn";
}

function isChinese(locale: "zh-cn" | "en"): boolean {
  return locale === "zh-cn";
}

function formatMonthDay(date: dayjs.Dayjs, locale: "zh-cn" | "en"): string {
  return date.locale(locale).format(isChinese(locale) ? "M月D日" : "MMM D");
}

function formatWeekday(date: dayjs.Dayjs, locale: "zh-cn" | "en"): string {
  return date.locale(locale).format(isChinese(locale) ? "ddd" : "dddd");
}

/**
 * Build localized relative-date labels for AI prompt examples.
 * Uses `baseDate` as the reference point to avoid client clock drift.
 */
export function getRelativeDateLabels(baseDate: Date): RelativeDateLabels {
  const locale = getLocale();
  const base = dayjs(baseDate).locale(locale);
  const tomorrow = base.add(1, "day");
  const dayAfterTomorrow = base.add(2, "day");
  const nextWeek = base.add(7, "day");

  const tomorrowLabel = formatMonthDay(tomorrow, locale);
  const dayAfterTomorrowLabel = formatMonthDay(dayAfterTomorrow, locale);
  const nextWeekDayLabel = formatWeekday(nextWeek, locale);
  const nextWeekDateLabel = formatMonthDay(nextWeek, locale);
  const formatted = formatMonthDay(base, locale);

  if (isChinese(locale)) {
    return {
      tomorrow: `明天（${tomorrowLabel}）`,
      dayAfterTomorrow: `后天（${dayAfterTomorrowLabel}）`,
      nextWeekDay: `下${nextWeekDayLabel}（${nextWeekDateLabel}）`,
      formatted,
    };
  }

  return {
    tomorrow: `tomorrow (${tomorrowLabel})`,
    dayAfterTomorrow: `day after tomorrow (${dayAfterTomorrowLabel})`,
    nextWeekDay: `next ${nextWeekDayLabel} (${nextWeekDateLabel})`,
    formatted,
  };
}
