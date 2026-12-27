import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { CreditApiService } from '../../../core/api/credit-api.service';
import { apiErrorStatus } from '../../../core/api/http-error';
import { CreditRequest } from '../../../core/api/models';
import { ToastService } from '../../../core/toast/toast.service';
import {
  INDICATIVE_APR,
  formatDateTime,
  formatDelay,
  formatMad,
  formatRelative,
  monthlyPayment,
} from '../../../core/utils/format';
import { ChannelBadgeComponent } from '../../../shared/channel-badge/channel-badge.component';
import { IconComponent } from '../../../shared/icon/icon.component';
import { StatusPillComponent } from '../../../shared/status-pill/status-pill.component';

@Component({
  selector: 'app-request-detail',
  standalone: true,
  imports: [RouterLink, IconComponent, StatusPillComponent, ChannelBadgeComponent],
  templateUrl: './request-detail.component.html',
  styleUrl: './request-detail.component.css',
})
export class RequestDetailComponent {
  private readonly route = inject(ActivatedRoute);
  private readonly creditApi = inject(CreditApiService);
  private readonly toast = inject(ToastService);

  protected readonly reference = signal('');
  protected readonly request = signal<CreditRequest | null>(null);
  protected readonly loading = signal(true);
  protected readonly refreshing = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly errorStatus = signal<number | null>(null);

  protected readonly monthly = computed(() => {
    const request = this.request();
    return request ? monthlyPayment(request.amount, request.durationMonths) : 0;
  });
  protected readonly totalRepayable = computed(() => {
    const request = this.request();
    return request ? this.monthly() * request.durationMonths : 0;
  });
  protected readonly totalCost = computed(() => {
    const request = this.request();
    return request ? Math.max(0, this.totalRepayable() - request.amount) : 0;
  });
  protected readonly aprPercent = Math.round(INDICATIVE_APR * 1000) / 10;

  constructor() {
    this.route.paramMap.pipe(takeUntilDestroyed()).subscribe((params) => {
      const reference = params.get('reference') ?? '';
      this.reference.set(reference);
      this.request.set(null);
      this.load(false);
    });
  }

  protected load(silent: boolean): void {
    const reference = this.reference();
    if (!reference) {
      return;
    }
    if (silent) {
      this.refreshing.set(true);
    } else {
      this.loading.set(true);
    }
    this.error.set(null);
    this.errorStatus.set(null);
    this.creditApi.getRequest(reference).subscribe({
      next: (request) => {
        this.request.set(request);
        this.loading.set(false);
        this.refreshing.set(false);
        if (silent) {
          const suffix = request.status === 'PENDING' ? 'still pending advisor review.' : `is now ${request.status.toLowerCase()}.`;
          this.toast.info('Request refreshed', `${request.reference} ${suffix}`);
        }
      },
      error: (err) => {
        const status = apiErrorStatus(err);
        this.errorStatus.set(status);
        if (status === 404) {
          this.error.set(
            'This reference does not exist, or it belongs to another client. Clients can only view their own requests.',
          );
        } else if (status === 403) {
          this.error.set('Your account is not allowed to view this credit request.');
        } else {
          this.error.set('The request details could not be loaded. Make sure the credit service is reachable.');
        }
        this.loading.set(false);
        this.refreshing.set(false);
      },
    });
  }

  protected durationYears(months: number): string {
    if (months < 12) {
      return 'under 1 year';
    }
    const years = Math.floor(months / 12);
    const rest = months % 12;
    const base = `${years} year${years > 1 ? 's' : ''}`;
    return rest === 0 ? base : `${base} ${rest} mo`;
  }

  protected readonly formatMad = formatMad;
  protected readonly formatDateTime = formatDateTime;
  protected readonly formatRelative = formatRelative;
  protected readonly formatDelay = formatDelay;
}
