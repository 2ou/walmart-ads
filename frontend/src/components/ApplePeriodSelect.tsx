import { CalendarOutlined } from '@ant-design/icons';
import { Select, type SelectProps } from 'antd';

/** The available periods are provided by the report API or the host form. */
export function ApplePeriodSelect({ className, classNames, ...props }: SelectProps<string>) {
  return (
    <Select<string>
      suffixIcon={<CalendarOutlined aria-hidden="true" />}
      getPopupContainer={(trigger: HTMLElement) => trigger.closest<HTMLElement>('dialog[open]') ?? document.body}
      {...props}
      className={['wb-apple-period-field', className].filter(Boolean).join(' ')}
      classNames={{
        ...classNames,
        popup: {
          ...classNames?.popup,
          root: ['wb-react-root wb-apple-period-popup', classNames?.popup?.root].filter(Boolean).join(' '),
        },
      }}
    />
  );
}
