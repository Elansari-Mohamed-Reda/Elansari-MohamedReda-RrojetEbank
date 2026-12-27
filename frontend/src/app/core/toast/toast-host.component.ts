import { Component, inject } from '@angular/core';
import { IconComponent, IconName } from '../../shared/icon/icon.component';
import { ToastKind, ToastService } from './toast.service';

@Component({
  selector: 'app-toast-host',
  standalone: true,
  imports: [IconComponent],
  template: `
    <div class="toast-stack" aria-live="polite" aria-atomic="false">
      @for (toast of toastService.toasts(); track toast.id) {
        <div class="toast" [class]="'toast toast-' + toast.kind" role="status">
          <span class="toast-icon"><app-icon [name]="iconFor(toast.kind)" [size]="17"></app-icon></span>
          <div class="toast-copy">
            <strong>{{ toast.title }}</strong>
            @if (toast.message) {
              <p>{{ toast.message }}</p>
            }
          </div>
          <button type="button" class="toast-close" (click)="toastService.dismiss(toast.id)" aria-label="Dismiss notification">
            <app-icon name="x" [size]="14"></app-icon>
          </button>
        </div>
      }
    </div>
  `,
  styles: [
    `
      .toast-stack {
        position: fixed;
        right: 22px;
        bottom: 22px;
        z-index: 1200;
        display: flex;
        flex-direction: column;
        gap: 10px;
        width: min(390px, calc(100vw - 32px));
        pointer-events: none;
      }
      .toast {
        pointer-events: auto;
        display: flex;
        align-items: flex-start;
        gap: 11px;
        background: var(--ink);
        color: var(--paper);
        border: 1px solid rgba(255, 255, 255, 0.1);
        border-radius: 16px;
        padding: 13px 13px 13px 14px;
        box-shadow: 0 18px 40px rgba(10, 22, 40, 0.28);
        animation: toast-in 0.28s cubic-bezier(0.2, 0.8, 0.2, 1);
      }
      .toast-icon {
        width: 30px;
        height: 30px;
        border-radius: 10px;
        display: grid;
        place-items: center;
        flex: none;
        background: rgba(201, 242, 123, 0.16);
        color: var(--lime);
      }
      .toast-error .toast-icon {
        background: rgba(201, 80, 59, 0.24);
        color: #ffb7a8;
      }
      .toast-info .toast-icon {
        background: rgba(255, 255, 255, 0.1);
        color: var(--paper);
      }
      .toast-copy {
        flex: 1;
        min-width: 0;
        padding-top: 1px;
      }
      .toast-copy strong {
        display: block;
        font-size: 13.5px;
        font-weight: 700;
        line-height: 1.35;
      }
      .toast-copy p {
        margin-top: 3px;
        font-size: 12.5px;
        line-height: 1.45;
        color: rgba(247, 244, 236, 0.74);
      }
      .toast-close {
        flex: none;
        width: 26px;
        height: 26px;
        border-radius: 8px;
        border: none;
        background: transparent;
        color: rgba(247, 244, 236, 0.6);
        display: grid;
        place-items: center;
      }
      .toast-close:hover {
        background: rgba(255, 255, 255, 0.1);
        color: var(--paper);
      }
      @keyframes toast-in {
        from {
          opacity: 0;
          transform: translateY(10px) scale(0.97);
        }
        to {
          opacity: 1;
          transform: translateY(0) scale(1);
        }
      }
    `,
  ],
})
export class ToastHostComponent {
  protected readonly toastService = inject(ToastService);

  protected iconFor(kind: ToastKind): IconName {
    if (kind === 'success') {
      return 'check';
    }
    if (kind === 'error') {
      return 'alert';
    }
    return 'info';
  }
}
