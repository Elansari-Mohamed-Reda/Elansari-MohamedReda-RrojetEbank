import { Component, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { CreditApiService } from '../../../core/api/credit-api.service';
import { apiErrorMessage } from '../../../core/api/http-error';
import { CreditRequest } from '../../../core/api/models';
import { AuthService } from '../../../core/auth/auth.service';
import { ToastService } from '../../../core/toast/toast.service';
import { INDICATIVE_APR, formatDateTime, formatMad, monthlyPayment } from '../../../core/utils/format';
import { ChannelBadgeComponent } from '../../../shared/channel-badge/channel-badge.component';
import { IconComponent } from '../../../shared/icon/icon.component';
import { StatusPillComponent } from '../../../shared/status-pill/status-pill.component';

type WizardStep = 1 | 2 | 3 | 4;

@Component({
  selector: 'app-new-request',
  standalone: true,
  imports: [RouterLink, IconComponent, StatusPillComponent, ChannelBadgeComponent],
  templateUrl: './new-request.component.html',
  styleUrl: './new-request.component.css',
})
export class NewRequestComponent {
  private readonly creditApi = inject(CreditApiService);
  private readonly toast = inject(ToastService);
  protected readonly auth = inject(AuthService);
  protected readonly nowIso = new Date().toISOString();

  protected readonly step = signal<WizardStep>(1);
  protected readonly amountInput = signal('');
  protected readonly amountTouched = signal(false);
  protected readonly duration = signal(24);
  protected readonly acknowledged = signal(false);
  protected readonly submitting = signal(false);
  protected readonly submitError = signal<string | null>(null);
  protected readonly created = signal<CreditRequest | null>(null);

  private idempotencyKey: string | null = null;

  protected readonly amountPresets = [5000, 15000, 30000, 75000, 150000];
  protected readonly durationPresets = [12, 24, 36, 48, 60, 72, 84];
  protected readonly aprPercent = Math.round(INDICATIVE_APR * 1000) / 10;

  protected readonly amount = computed<number | null>(() => {
    const raw = this.amountInput().trim().replace(/,/g, '').replace(/\s/g, '').replace(/^MAD/i, '');
    if (!raw) {
      return null;
    }
    if (!/^\d+(\.\d{1,2})?$/.test(raw)) {
      return null;
    }
    const parsed = Number(raw);
    return Number.isFinite(parsed) ? parsed : null;
  });

  protected readonly amountError = computed<string | null>(() => {
    const raw = this.amountInput().trim();
    if (!raw) {
      return this.amountTouched() ? 'Enter the amount you would like to finance.' : null;
    }
    const value = this.amount();
    if (value === null) {
      return 'Use a number with up to 2 decimal places, for example 25000.';
    }
    if (value < 1000) {
      return 'The minimum amount is MAD 1,000.';
    }
    if (value > 500000) {
      return 'The maximum amount is MAD 500,000.';
    }
    return null;
  });

  protected readonly amountValid = computed(() => this.amount() !== null && this.amountError() === null);
  protected readonly durationValid = computed(() => this.duration() >= 6 && this.duration() <= 84);

  protected readonly monthly = computed(() => {
    const value = this.amount();
    if (value === null || !this.amountValid()) {
      return 0;
    }
    return monthlyPayment(value, this.duration());
  });
  protected readonly totalRepayable = computed(() => this.monthly() * this.duration());
  protected readonly totalCost = computed(() => Math.max(0, this.totalRepayable() - (this.amount() ?? 0)));
  protected readonly yearsLabel = computed(() => {
    const months = this.duration();
    const years = Math.floor(months / 12);
    const rest = months % 12;
    if (years === 0) {
      return `${months} months`;
    }
    const yearPart = `${years} year${years > 1 ? 's' : ''}`;
    return rest === 0 ? `${yearPart} (${months} months)` : `${yearPart} ${rest} mo (${months} months)`;
  });
  protected readonly sliderProgress = computed(() => ((this.duration() - 6) / (84 - 6)) * 100);

  protected readonly steps: Array<{ id: WizardStep; label: string; hint: string }> = [
    { id: 1, label: 'Amount', hint: 'How much do you need?' },
    { id: 2, label: 'Duration', hint: 'Choose your repayment pace' },
    { id: 3, label: 'Review', hint: 'Confirm and deposit' },
  ];

  protected onAmountInput(event: Event): void {
    const value = (event.target as HTMLInputElement).value;
    this.amountInput.set(value);
    this.amountTouched.set(true);
    this.idempotencyKey = null;
  }

  protected setAmountPreset(value: number): void {
    this.amountInput.set(String(value));
    this.amountTouched.set(true);
    this.idempotencyKey = null;
  }

  protected continueFromAmount(): void {
    this.amountTouched.set(true);
    if (!this.amountValid()) {
      return;
    }
    this.step.set(2);
  }

  protected setDuration(value: number): void {
    const clamped = Math.min(84, Math.max(6, Math.round(value)));
    this.duration.set(clamped);
    this.idempotencyKey = null;
  }

  protected onDurationInput(event: Event): void {
    const value = Number((event.target as HTMLInputElement).value);
    if (Number.isFinite(value)) {
      this.setDuration(value);
    }
  }

  protected nudgeDuration(delta: number): void {
    this.setDuration(this.duration() + delta);
  }

  protected continueFromDuration(): void {
    if (!this.durationValid()) {
      return;
    }
    this.idempotencyKey = this.idempotencyKey ?? this.newIdempotencyKey();
    this.submitError.set(null);
    this.step.set(3);
  }

  protected back(): void {
    const current = this.step();
    if (current === 2) {
      this.step.set(1);
    } else if (current === 3) {
      this.step.set(2);
    }
    this.submitError.set(null);
  }

  protected toggleAcknowledged(): void {
    this.acknowledged.update((value) => !value);
  }

  protected submit(): void {
    if (this.submitting() || !this.amountValid() || this.duration() < 6 || this.duration() > 84) {
      return;
    }
    if (!this.acknowledged()) {
      this.submitError.set('Please confirm that the request details are correct before depositing.');
      return;
    }
    const amount = this.amount();
    if (amount === null) {
      return;
    }
    this.idempotencyKey = this.idempotencyKey ?? this.newIdempotencyKey();
    this.submitting.set(true);
    this.submitError.set(null);
    this.creditApi.createRequest({ amount, durationMonths: this.duration() }, this.idempotencyKey).subscribe({
      next: (request) => {
        this.submitting.set(false);
        this.created.set(request);
        this.step.set(4);
        this.toast.success('Credit request deposited', `Reference ${request.reference} is now pending advisor review.`);
      },
      error: (err) => {
        this.submitting.set(false);
        this.submitError.set(
          apiErrorMessage(err, 'The request could not be deposited. Your reference was not created; please try again.'),
        );
      },
    });
  }

  protected reset(): void {
    this.step.set(1);
    this.amountInput.set('');
    this.amountTouched.set(false);
    this.duration.set(24);
    this.acknowledged.set(false);
    this.submitError.set(null);
    this.submitting.set(false);
    this.created.set(null);
    this.idempotencyKey = null;
  }

  protected stepState(id: WizardStep): 'done' | 'active' | 'todo' {
    if (this.step() === 4) {
      return 'done';
    }
    if (id < this.step()) {
      return 'done';
    }
    if (id === this.step()) {
      return 'active';
    }
    return 'todo';
  }

  protected jumpTo(id: WizardStep): void {
    if (this.step() === 4) {
      return;
    }
    if (id === 1) {
      this.step.set(1);
      return;
    }
    if (id === 2 && this.amountValid()) {
      this.step.set(2);
      return;
    }
    if (id === 3 && this.amountValid() && this.durationValid()) {
      this.idempotencyKey = this.idempotencyKey ?? this.newIdempotencyKey();
      this.step.set(3);
    }
  }

  private newIdempotencyKey(): string {
    if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
      return crypto.randomUUID();
    }
    return `web-${Date.now()}-${Math.random().toString(36).slice(2, 12)}`;
  }

  protected readonly formatMad = formatMad;
  protected readonly formatDateTime = formatDateTime;
}
