import { ConfigProvider, DatePicker, TimePicker } from 'antd';
import type { ThemeConfig } from 'antd';
import zhCN from 'antd/locale/zh_CN';
import dayjs, { type Dayjs } from 'dayjs';
import 'dayjs/locale/zh-cn';
import customParseFormat from 'dayjs/plugin/customParseFormat';
import { useId, useMemo, useRef, useState, type ComponentRef, type KeyboardEvent, type ReactNode } from 'react';
import { getWorkbenchTheme } from '../theme/workbenchTheme';

dayjs.extend(customParseFormat);

export type AppleDatePickerMode = 'date' | 'datetime-local' | 'month' | 'time';

export interface AppleDatePickerProps {
  id?: string;
  /** Browser form date/time string in the selected mode, or empty. */
  value: string;
  onChange: (value: string) => void;
  mode?: AppleDatePickerMode;
  min?: string;
  max?: string;
  disabled?: boolean;
  required?: boolean;
  placeholder?: string;
  ariaLabel?: string;
  ariaLabelledBy?: string;
  ariaDescribedBy?: string;
  invalid?: boolean;
  className?: string;
  onBlur?: () => void;
  onOpenChange?: (open: boolean) => void;
}

const FORMATS: Record<AppleDatePickerMode, string> = {
  date: 'YYYY-MM-DD',
  'datetime-local': 'YYYY-MM-DD HH:mm',
  month: 'YYYY-MM',
  time: 'HH:mm',
};

const PANEL_LABELS: Record<AppleDatePickerMode, string> = {
  date: '选择日期',
  'datetime-local': '选择日期和时间',
  month: '选择月份',
  time: '选择时间',
};

const datePickerLocale = {
  ...zhCN,
  DatePicker: {
    ...zhCN.DatePicker!,
    lang: {
      ...zhCN.DatePicker!.lang,
      yearFormat: 'YYYY',
      monthFormat: 'MM',
    },
  },
};

const HOURS = Array.from({ length: 24 }, (_, hour) => hour);
const MINUTES_AND_SECONDS = Array.from({ length: 60 }, (_, unit) => unit);

const workbenchTheme = getWorkbenchTheme();
const datePickerTheme: ThemeConfig = {
  ...workbenchTheme,
  token: {
    ...workbenchTheme.token,
    controlHeight: 36,
    borderRadiusSM: 8,
  },
  components: {
    ...workbenchTheme.components,
    DatePicker: {
      cellHeight: 34,
      cellWidth: 36,
      textHeight: 40,
      timeColumnHeight: 204,
      timeColumnWidth: 56,
      timeCellHeight: 32,
      cellHoverBg: '#eff3f8',
      cellBgDisabled: '#f5f5f7',
    },
  },
};

function parseValue(value: string | undefined, formats: string[]): Dayjs | undefined {
  if (!value) return;
  const parsed = dayjs(value.replace('T', ' '), formats, true);
  return parsed.isValid() ? parsed : undefined;
}

function getPopupContainer(trigger: HTMLElement): HTMLElement {
  // Body portals fall below a native modal and outside the header range popover's click boundary.
  return trigger.closest<HTMLElement>('dialog[open], [data-custom-period-control]') ?? document.body;
}

function secondsOfDay(date: Dayjs): number {
  return date.hour() * 3600 + date.minute() * 60 + date.second();
}

function disabledClock(lower: Dayjs | undefined, upper: Dayjs | undefined, allowOvernight: boolean) {
  if (!lower && !upper) return {};
  const min = lower ? secondsOfDay(lower) : 0;
  const max = upper ? secondsOfDay(upper) : 86399;
  const overnight = allowOvernight && min > max;
  const isOutside = (start: number, end: number) =>
    overnight ? start > max && end < min : end < min || start > max;
  return {
    disabledHours: () => HOURS.filter((hour) => isOutside(hour * 3600, hour * 3600 + 3599)),
    disabledMinutes: (hour: number) => MINUTES_AND_SECONDS.filter((minute) => {
      const start = hour * 3600 + minute * 60;
      return isOutside(start, start + 59);
    }),
    disabledSeconds: (hour: number, minute: number) => MINUTES_AND_SECONDS.filter((second) => {
      const time = hour * 3600 + minute * 60 + second;
      return isOutside(time, time);
    }),
  };
}

/** Shared workbench calendar and time field. Keeps wall-clock values in the existing form format. */
export function AppleDatePicker({
  id,
  value,
  onChange,
  mode = 'date',
  min,
  max,
  disabled,
  required,
  placeholder,
  ariaLabel,
  ariaLabelledBy,
  ariaDescribedBy,
  invalid,
  className,
  onBlur,
  onOpenChange,
}: AppleDatePickerProps) {
  const pickerRef = useRef<ComponentRef<typeof DatePicker>>(null);
  const panelId = useId();
  const [open, setOpen] = useState(false);
  const updateOpen = (next: boolean) => {
    setOpen(next);
    onOpenChange?.(next);
  };
  const closeFromKeyboard = (event: KeyboardEvent) => {
    if (event.key !== 'Escape' || !open) return;
    event.preventDefault();
    event.stopPropagation();
    pickerRef.current?.focus({ preventScroll: true });
    updateOpen(false);
  };
  const showsTime = mode === 'datetime-local' || mode === 'time';
  const hasSeconds = showsTime && [value, min, max].some((item) => item && /:\d\d:\d\d$/.test(item));
  const baseFormat = FORMATS[mode];
  const format = hasSeconds ? baseFormat + ':ss' : baseFormat;
  const formats = useMemo(() => hasSeconds ? [format, baseFormat] : [format], [baseFormat, format, hasSeconds]);
  const selectedValue = useMemo(() => parseValue(value, formats) ?? null, [formats, value]);
  const lower = parseValue(min, formats);
  const upper = parseValue(max, formats);
  const widthClass = className ? 'wb-apple-date-picker ' + className : 'wb-apple-date-picker';
  const props = {
    id,
    className: widthClass,
    classNames: { popup: { root: 'wb-react-root wb-apple-date-popup' } },
    disabled,
    required,
    placeholder: placeholder ?? format,
    'aria-label': ariaLabel,
    'aria-labelledby': ariaLabelledBy,
    'aria-describedby': ariaDescribedBy,
    'aria-invalid': invalid || undefined,
    'aria-haspopup': 'dialog' as const,
    'aria-expanded': open,
    'aria-controls': open ? panelId : undefined,
    role: 'combobox',
    status: invalid ? 'error' as const : undefined,
    allowClear: !required,
    format: formats,
    value: selectedValue,
    onChange: (selected: Dayjs | null) => {
      const formatted = selected?.format(format) ?? '';
      onChange(mode === 'datetime-local' ? formatted.replace(' ', 'T') : formatted);
    },
    getPopupContainer,
    popupAlign: {
      offset: [0, 0],
      overflow: { adjustX: true, adjustY: true, shiftX: true, shiftY: true },
      htmlRegion: 'visible' as const,
    },
    onBlur,
    open: disabled ? false : open,
    onOpenChange: updateOpen,
    onKeyDown: (event: KeyboardEvent<HTMLElement>) => {
      closeFromKeyboard(event);
      // Enter with a visible picker confirms the field before the surrounding form can submit.
      if (event.key === 'Enter' && open) event.preventDefault();
    },
    panelRender: (panel: ReactNode) => (
      <div id={panelId} role="dialog" aria-label={PANEL_LABELS[mode]} onKeyDown={closeFromKeyboard}>
        {panel}
      </div>
    ),
  };

  return (
    <ConfigProvider locale={datePickerLocale} theme={datePickerTheme}>
      {mode === 'time' ? (
        <TimePicker
          {...props}
          ref={pickerRef}
          disabledTime={() => disabledClock(lower, upper, true)}
        />
      ) : (
        <DatePicker
          {...props}
          ref={pickerRef}
          picker={mode === 'month' ? 'month' : 'date'}
          minDate={lower}
          maxDate={upper}
          showTime={mode === 'datetime-local' ? {
            format: hasSeconds ? 'HH:mm:ss' : 'HH:mm',
            disabledTime: (date) => disabledClock(
              lower?.isSame(date, 'day') ? lower : undefined,
              upper?.isSame(date, 'day') ? upper : undefined,
              false,
            ),
          } : undefined}
        />
      )}
    </ConfigProvider>
  );
}
