import styles from './LanguagePicker.module.css';
import { useEffect, useId, useRef, useState, type KeyboardEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { setLanguage } from '../i18n';
import { cx } from '../cx';
import { Icon } from './Icon';

const languages = [
  { value: 'zh-CN', label: '简体中文' },
  { value: 'en', label: 'English' },
] as const;

/** `pill` is the compact globe trigger used in the top bar of sign-in pages. */
export function LanguagePicker({ variant = 'field' }: { variant?: 'field' | 'pill' }) {
  const { t, i18n } = useTranslation();
  const id = useId();
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const [open, setOpen] = useState(false);
  const selected = Math.max(
    0,
    languages.findIndex(({ value }) => value === i18n.language),
  );
  const [active, setActive] = useState(selected);

  useEffect(() => {
    if (!open) return;
    const outside = (event: PointerEvent) => {
      if (!root.current?.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener('pointerdown', outside);
    return () => document.removeEventListener('pointerdown', outside);
  }, [open]);

  const choose = (index: number) => {
    setOpen(false);
    trigger.current?.focus();
    void setLanguage(languages[index].value, true);
  };
  const onKeyDown = (event: KeyboardEvent<HTMLButtonElement>) => {
    switch (event.key) {
      case 'ArrowDown':
      case 'ArrowUp':
        event.preventDefault();
        setActive(
          open
            ? (active + (event.key === 'ArrowDown' ? 1 : -1) + languages.length) % languages.length
            : selected,
        );
        setOpen(true);
        break;
      case 'Home':
      case 'End':
        event.preventDefault();
        setActive(event.key === 'Home' ? 0 : languages.length - 1);
        setOpen(true);
        break;
      case 'Enter':
      case ' ':
        event.preventDefault();
        if (open) choose(active);
        else {
          setActive(selected);
          setOpen(true);
        }
        break;
      case 'Escape':
        if (open) {
          event.preventDefault();
          event.stopPropagation();
          setOpen(false);
        }
        break;
      case 'Tab':
        setOpen(false);
        break;
      default: {
        if (event.key.length !== 1 || event.ctrlKey || event.altKey || event.metaKey) break;
        const index = languages.findIndex(({ label }) =>
          label.toLowerCase().startsWith(event.key.toLowerCase()),
        );
        if (index >= 0) {
          event.preventDefault();
          setActive(index);
          setOpen(true);
        }
      }
    }
  };

  return (
    <div
      ref={root}
      className={cx(styles.languagePicker, variant === 'pill' && styles.pill)}
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) setOpen(false);
      }}
    >
      <button
        ref={trigger}
        type="button"
        role="combobox"
        className="language-select"
        aria-label={t('app.language')}
        aria-haspopup="listbox"
        aria-expanded={open}
        aria-controls={open ? id : undefined}
        aria-activedescendant={open ? `${id}-${active}` : undefined}
        onKeyDown={onKeyDown}
        onClick={() => {
          setActive(selected);
          setOpen((value) => !value);
        }}
      >
        {variant === 'pill' && <Icon name="globe" className={styles.icon} />}
        <span>{languages[selected].label}</span>
        {variant === 'pill' && <Icon name="chevron-down" className={styles.icon} />}
      </button>
      {open && (
        <div id={id} role="listbox" aria-label={t('app.language')} className={styles.languageMenu}>
          {languages.map(({ value, label }, index) => (
            <button
              id={`${id}-${index}`}
              key={value}
              type="button"
              role="option"
              tabIndex={-1}
              aria-selected={index === selected}
              className={index === active ? 'language-option active' : 'language-option'}
              onPointerMove={() => setActive(index)}
              onMouseDown={(event) => event.preventDefault()}
              onClick={() => choose(index)}
            >
              <span className="language-option-label">{label}</span>
              <span aria-hidden="true">{index === selected ? '✓' : ''}</span>
            </button>
          ))}
        </div>
      )}
    </div>
  );
}
