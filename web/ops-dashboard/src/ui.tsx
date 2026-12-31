import { type FormEvent, type ReactNode } from 'react';

export const UUID_PATTERN =
  '[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}';
export const isUuid = (text: string) =>
  new RegExp('^' + UUID_PATTERN + '$').test(text);

export function field(data: FormData, name: string) {
  const value = data.get(name);
  return typeof value === 'string' ? value.trim() : '';
}

export function formData(event: FormEvent<HTMLFormElement>) {
  event.preventDefault();
  return new FormData(event.currentTarget);
}

export function Problem({ error }: { error: unknown }) {
  if (!error) return null;
  return (
    <p className="notice error" role="alert">
      {error instanceof Error ? error.message : String(error)}
    </p>
  );
}

export function PageTitle({
  title,
  children,
}: {
  title: string;
  children?: ReactNode;
}) {
  return (
    <div className="page-title">
      <h1>{title}</h1>
      {children}
    </div>
  );
}

export function ReadOnly({ what }: { what: string }) {
  return (
    <p className="notice">
      Your account can look but not change anything. {what} needs an operator.
    </p>
  );
}

export function Status({ value }: { value: string }) {
  const tone = ['COMPLETED', 'RESOLVED', 'closed'].includes(value)
    ? 'good'
    : ['FAILED', 'COMPENSATED', 'OPEN', 'open', 'forced_open'].includes(value)
      ? 'bad'
      : 'waiting';
  return <span className={'status ' + tone}>{value.replaceAll('_', ' ')}</span>;
}

export function Time({ at }: { at: string }) {
  return (
    <time dateTime={at} title={at}>
      {at
        .replace('T', ' ')
        .replace(/\.\d+Z$/, 'Z')
        .replace('Z', ' UTC')}
    </time>
  );
}
