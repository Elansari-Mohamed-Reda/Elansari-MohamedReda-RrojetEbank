import { Injectable, signal } from '@angular/core';

export type ToastKind = 'success' | 'error' | 'info';

export interface Toast {
  id: number;
  kind: ToastKind;
  title: string;
  message?: string;
}

@Injectable({ providedIn: 'root' })
export class ToastService {
  readonly toasts = signal<Toast[]>([]);
  private sequence = 0;

  success(title: string, message?: string): void {
    this.push('success', title, message, 4800);
  }

  error(title: string, message?: string): void {
    this.push('error', title, message, 7200);
  }

  info(title: string, message?: string): void {
    this.push('info', title, message, 4500);
  }

  dismiss(id: number): void {
    this.toasts.update((toasts) => toasts.filter((toast) => toast.id !== id));
  }

  private push(kind: ToastKind, title: string, message: string | undefined, ttlMs: number): void {
    const id = ++this.sequence;
    this.toasts.update((toasts) => [...toasts.slice(-3), { id, kind, title, message }]);
    window.setTimeout(() => this.dismiss(id), ttlMs);
  }
}
