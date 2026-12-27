import { Component, DestroyRef, HostListener, OnInit, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { forkJoin, timer } from 'rxjs';
import { CreditApiService } from '../../../core/api/credit-api.service';
import { apiErrorStatus, apiErrorMessage } from '../../../core/api/http-error';
import { InsightApiService } from '../../../core/api/insight-api.service';
import {
  ChannelMetrics,
  CreditRequest,
  DashboardResponse,
  Decision,
  ProjectionSnapshot,
  ProjectionStatus,
} from '../../../core/api/models';
import { ToastService } from '../../../core/toast/toast.service';
import {
  formatDateTime,
  formatDelay,
  formatMad,
  formatRelative,
  monthlyPayment,
  startOfToday,
} from '../../../core/utils/format';
import { ChannelBadgeComponent } from '../../../shared/channel-badge/channel-badge.component';
import { IconComponent } from '../../../shared/icon/icon.component';
import { StatusPillComponent } from '../../../shared/status-pill/status-pill.component';
import { TimelineDrawerComponent } from '../../../shared/timeline-drawer/timeline-drawer.component';

type Period = 'ALL' | 'TODAY' | '7D' | '30D' | 'CUSTOM';
type QueueFilter = 'PENDING' | 'ALL' | 'DECIDED';
type QueueChannel = 'ALL' | 'WEB' | 'TELEGRAM';

const EMPTY_CHANNEL: ChannelMetrics = { total: 0, pending: 0, accepted: 0, refused: 0 };

@Component({
  selector: 'app-advisor-desk',
  standalone: true,
  imports: [RouterLink, IconComponent, StatusPillComponent, ChannelBadgeComponent, TimelineDrawerComponent],
  templateUrl: './desk.component.html',
  styleUrl: './desk.component.css',
})
export class DeskComponent implements OnInit {
  private readonly creditApi = inject(CreditApiService);
  private readonly insightApi = inject(InsightApiService);
  private readonly toast = inject(ToastService);
  private readonly destroyRef = inject(DestroyRef);

  // ————— Dashboard (Kafka-fed read model) —————
  protected readonly dashboard = signal<DashboardResponse | null>(null);
  protected readonly dashboardLoading = signal(true);
  protected readonly dashboardError = signal<string | null>(null);
  protected readonly dashboardUpdatedAt = signal<Date | null>(null);

  // ————— Credit queue (operational source of truth) —————
  protected readonly requests = signal<CreditRequest[] | null>(null);
  protected readonly requestsLoading = signal(true);
  protected readonly requestsError = signal<string | null>(null);

  protected readonly refreshing = signal(false);

  // ————— Deposit-period filter —————
  protected readonly period = signal<Period>('ALL');
  protected readonly customFrom = signal('');
  protected readonly customTo = signal('');
  protected readonly periodError = signal<string | null>(null);
  protected readonly periodOptions: Array<{ id: Period; label: string }> = [
    { id: 'ALL', label: 'All time' },
    { id: 'TODAY', label: 'Today' },
    { id: '7D', label: 'Last 7 days' },
    { id: '30D', label: 'Last 30 days' },
    { id: 'CUSTOM', label: 'Custom range' },
  ];

  // ————— Queue tabs —————
  protected readonly queueFilter = signal<QueueFilter>('PENDING');
  protected readonly queueChannel = signal<QueueChannel>('ALL');
  protected readonly queueTabs: Array<{ id: QueueFilter; label: string }> = [
    { id: 'PENDING', label: 'Pending queue' },
    { id: 'ALL', label: 'All requests' },
    { id: 'DECIDED', label: 'Processed' },
  ];

  // ————— Decision modal —————
  protected readonly selected = signal<CreditRequest | null>(null);
  protected readonly decision = signal<Decision | null>(null);
  protected readonly reason = signal('');
  protected readonly formTouched = signal(false);
  protected readonly submitError = signal<string | null>(null);
  protected readonly submitting = signal(false);

  protected readonly reasonTemplates = computed<Array<{ label: string; text: string }>>(() => {
    if (this.decision() === 'ACCEPTED') {
      return [
        {
          label: 'Affordable & complete',
          text: 'Stable repayment capacity confirmed after reviewing income and existing commitments. The requested amount fits our affordability policy.',
        },
        {
          label: 'Fits credit policy',
          text: 'The request satisfies our credit policy criteria and the indicative monthly payment remains within the recommended debt-to-income ratio.',
        },
      ];
    }
    if (this.decision() === 'REFUSED') {
      return [
        {
          label: 'Debt ratio too high',
          text: 'The debt-to-income ratio exceeds our lending policy limit for this amount and duration. A lower amount or longer duration may be considered.',
        },
        {
          label: 'Insufficient documents',
          text: 'The documents provided do not sufficiently evidence stable income. Please resubmit with recent payslips or bank statements.',
        },
      ];
    }
    return [];
  });

  protected readonly reasonError = computed<string | null>(() => {
    if (!this.formTouched()) {
      return null;
    }
    if (!this.decision()) {
      return 'Choose whether to accept or refuse this request.';
    }
    const trimmed = this.reason().trim();
    if (!trimmed) {
      return 'A written reason is required — the client will read it in their notification.';
    }
    if (trimmed.length < 3) {
      return 'The reason must contain at least 3 characters.';
    }
    if (this.reason().length > 500) {
      return 'The reason must not exceed 500 characters.';
    }
    return null;
  });

  // ————— Timeline drawer —————
  protected readonly timelineReference = signal<string | null>(null);

  // ————— Derived dashboard values —————
  protected readonly webMetrics = computed<ChannelMetrics>(() => {
    const metrics = this.dashboard()?.byChannel?.['WEB'];
    return metrics ? metrics : EMPTY_CHANNEL;
  });
  protected readonly telegramMetrics = computed<ChannelMetrics>(() => {
    const metrics = this.dashboard()?.byChannel?.['TELEGRAM'];
    return metrics ? metrics : EMPTY_CHANNEL;
  });
  protected readonly webShare = computed(() => {
    const total = this.webMetrics().total + this.telegramMetrics().total;
    return total === 0 ? 0 : Math.round((this.webMetrics().total / total) * 100);
  });
  protected readonly telegramShare = computed(() => {
    const total = this.webMetrics().total + this.telegramMetrics().total;
    return total === 0 ? 0 : 100 - this.webShare();
  });
  protected readonly projection = computed<ProjectionSnapshot | null>(() => this.dashboard()?.projection ?? null);

  protected readonly periodCaption = computed(() => {
    const period = this.period();
    const now = new Date();
    switch (period) {
      case 'TODAY':
        return `Deposits made today since ${formatDateTime(startOfToday())}`;
      case '7D': {
        const from = new Date(now.getTime() - 7 * 24 * 3600 * 1000);
        return `Deposits from ${formatDateTime(from)} until now`;
      }
      case '30D': {
        const from = new Date(now.getTime() - 30 * 24 * 3600 * 1000);
        return `Deposits from ${formatDateTime(from)} until now`;
      }
      case 'CUSTOM': {
        const from = this.parseLocal(this.customFrom());
        const to = this.parseLocal(this.customTo());
        if (!from && !to) {
          return 'Choose a start and/or end date, then apply the range.';
        }
        return `Deposits from ${from ? formatDateTime(from) : 'the beginning'} to ${to ? formatDateTime(to) : 'now'}`;
      }
      default:
        return 'All deposited requests, regardless of date';
    }
  });

  // ————— Derived queue values —————
  protected readonly queueCounts = computed(() => {
    const list = this.requests() ?? [];
    const pending = list.filter((request) => request.status === 'PENDING').length;
    return { ALL: list.length, PENDING: pending, DECIDED: list.length - pending };
  });

  protected readonly queueList = computed(() => {
    const filter = this.queueFilter();
    const channel = this.queueChannel();
    const list = (this.requests() ?? []).filter((request) => {
      if (filter === 'PENDING' && request.status !== 'PENDING') {
        return false;
      }
      if (filter === 'DECIDED' && request.status === 'PENDING') {
        return false;
      }
      if (channel !== 'ALL' && request.channel !== channel) {
        return false;
      }
      return true;
    });
    return [...list].sort((a, b) => {
      const diff = new Date(a.depositedAt).getTime() - new Date(b.depositedAt).getTime();
      return filter === 'PENDING' ? diff : -diff;
    });
  });

  ngOnInit(): void {
    this.loadRequests(false);
    this.loadDashboard(false);

    timer(5000, 5000)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        if (!document.hidden) {
          this.loadDashboard(true);
        }
      });

    timer(8000, 8000)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        if (!document.hidden) {
          this.loadRequests(true);
        }
      });
  }

  // ————— Loading —————

  protected loadDashboard(silent: boolean): void {
    const range = this.resolveRange(false);
    if (range.error) {
      this.periodError.set(range.error);
      return;
    }
    this.periodError.set(null);
    if (!silent) {
      if (!this.dashboard()) {
        this.dashboardLoading.set(true);
      }
    }
    this.insightApi.dashboard(range.from, range.to).subscribe({
      next: (dashboard) => {
        this.dashboard.set(dashboard);
        this.dashboardUpdatedAt.set(new Date(dashboard.generatedAt));
        this.dashboardError.set(null);
        this.dashboardLoading.set(false);
      },
      error: (err) => {
        this.dashboardError.set(
          apiErrorMessage(err, 'The Kafka-fed advisor read model could not be loaded.'),
        );
        this.dashboardLoading.set(false);
      },
    });
  }

  protected loadRequests(silent: boolean): void {
    if (!silent) {
      if (!this.requests()) {
        this.requestsLoading.set(true);
      }
    }
    this.creditApi.listRequests().subscribe({
      next: (requests) => {
        this.requests.set(requests);
        this.requestsError.set(null);
        this.requestsLoading.set(false);
      },
      error: (err) => {
        this.requestsError.set(apiErrorMessage(err, 'The credit request queue could not be loaded.'));
        this.requestsLoading.set(false);
      },
    });
  }

  protected manualRefresh(): void {
    if (this.refreshing()) {
      return;
    }
    const range = this.resolveRange(false);
    if (range.error) {
      this.periodError.set(range.error);
      return;
    }
    this.periodError.set(null);
    this.refreshing.set(true);
    forkJoin({
      dashboard: this.insightApi.dashboard(range.from, range.to),
      requests: this.creditApi.listRequests(),
    }).subscribe({
      next: ({ dashboard, requests }) => {
        this.dashboard.set(dashboard);
        this.dashboardUpdatedAt.set(new Date(dashboard.generatedAt));
        this.dashboardError.set(null);
        this.dashboardLoading.set(false);
        this.requests.set(requests);
        this.requestsError.set(null);
        this.requestsLoading.set(false);
        this.refreshing.set(false);
        this.toast.info('Advisor desk refreshed', 'Queue and Kafka read-model metrics are up to date.');
      },
      error: (err) => {
        this.refreshing.set(false);
        this.toast.error('Refresh failed', apiErrorMessage(err));
      },
    });
  }

  // ————— Period filter —————

  protected setPeriod(period: Period): void {
    if (this.period() === period) {
      return;
    }
    this.period.set(period);
    this.periodError.set(null);
    if (period !== 'CUSTOM') {
      this.loadDashboard(this.dashboard() !== null);
    }
  }

  protected onCustomFrom(event: Event): void {
    this.customFrom.set((event.target as HTMLInputElement).value);
  }

  protected onCustomTo(event: Event): void {
    this.customTo.set((event.target as HTMLInputElement).value);
  }

  protected applyCustomRange(): void {
    if (!this.customFrom() && !this.customTo()) {
      this.periodError.set('Choose a start date, an end date, or both to apply a custom deposit period.');
      return;
    }
    this.loadDashboard(this.dashboard() !== null);
  }

  protected clearCustomRange(): void {
    this.customFrom.set('');
    this.customTo.set('');
    this.periodError.set(null);
    if (this.period() === 'CUSTOM') {
      this.loadDashboard(this.dashboard() !== null);
    }
  }

  private parseLocal(value: string): Date | null {
    if (!value) {
      return null;
    }
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? null : date;
  }

  private resolveRange(strictEmptyCustom: boolean): { from?: string; to?: string; error?: string } {
    const period = this.period();
    const now = new Date();
    if (period === 'TODAY') {
      return { from: startOfToday().toISOString() };
    }
    if (period === '7D') {
      return { from: new Date(now.getTime() - 7 * 24 * 3600 * 1000).toISOString() };
    }
    if (period === '30D') {
      return { from: new Date(now.getTime() - 30 * 24 * 3600 * 1000).toISOString() };
    }
    if (period === 'CUSTOM') {
      const fromDate = this.parseLocal(this.customFrom());
      const toDate = this.parseLocal(this.customTo());
      if (strictEmptyCustom && !fromDate && !toDate) {
        return { error: 'Choose a start date, an end date, or both to apply a custom deposit period.' };
      }
      if (this.customFrom() && !fromDate) {
        return { error: 'The custom start date is not valid.' };
      }
      if (this.customTo() && !toDate) {
        return { error: 'The custom end date is not valid.' };
      }
      if (fromDate && toDate && fromDate.getTime() > toDate.getTime()) {
        return { error: 'The start of the deposit period must be before (or equal to) the end.' };
      }
      const toInclusive = toDate ? new Date(toDate.getTime() + 59_999) : null;
      return {
        from: fromDate ? fromDate.toISOString() : undefined,
        to: toInclusive ? toInclusive.toISOString() : undefined,
      };
    }
    return {};
  }

  // ————— Queue controls —————

  protected setQueueFilter(filter: QueueFilter): void {
    this.queueFilter.set(filter);
  }

  protected setQueueChannel(channel: QueueChannel): void {
    this.queueChannel.set(channel);
  }

  // ————— Decision modal —————

  protected openDecision(request: CreditRequest): void {
    if (request.status !== 'PENDING') {
      this.openTimeline(request.reference);
      return;
    }
    this.selected.set(request);
    this.decision.set(null);
    this.reason.set('');
    this.formTouched.set(false);
    this.submitError.set(null);
    this.submitting.set(false);
  }

  protected closeDecision(): void {
    if (this.submitting()) {
      return;
    }
    this.selected.set(null);
  }

  protected chooseDecision(decision: Decision): void {
    this.decision.set(decision);
    this.submitError.set(null);
  }

  protected onReasonInput(event: Event): void {
    this.reason.set((event.target as HTMLTextAreaElement).value);
    this.submitError.set(null);
  }

  protected useTemplate(text: string): void {
    this.reason.set(text);
    this.submitError.set(null);
  }

  protected submitDecision(): void {
    const request = this.selected();
    if (!request || this.submitting()) {
      return;
    }
    this.formTouched.set(true);
    const decision = this.decision();
    const trimmedReason = this.reason().trim();
    if (!decision || trimmedReason.length < 3 || trimmedReason.length > 500 || this.reason().length > 500) {
      return;
    }
    this.submitting.set(true);
    this.submitError.set(null);
    this.creditApi.decide(request.reference, { decision, reason: trimmedReason }).subscribe({
      next: (updated) => {
        this.submitting.set(false);
        this.selected.set(null);
        this.applyDecisionLocally(updated);
        const verb = updated.status === 'ACCEPTED' ? 'accepted' : 'refused';
        this.toast.success(
          `Request ${updated.reference} ${verb}`,
          `Decision saved. The client notification and the Kafka read model update within seconds.`,
        );
        this.scheduleReadModelRefresh();
      },
      error: (err) => {
        this.submitting.set(false);
        const status = apiErrorStatus(err);
        if (status === 409 || status === 404) {
          this.loadRequests(true);
          this.scheduleReadModelRefresh();
        }
        this.submitError.set(apiErrorMessage(err, 'The decision could not be recorded. Please try again.'));
      },
    });
  }

  private applyDecisionLocally(updated: CreditRequest): void {
    this.requests.update((list) =>
      (list ?? []).map((request) => (request.reference === updated.reference ? updated : request)),
    );
  }

  private scheduleReadModelRefresh(): void {
    timer(900)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        this.loadDashboard(true);
        this.loadRequests(true);
      });
    timer(2800)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        this.loadDashboard(true);
        this.loadRequests(true);
      });
  }

  // ————— Timeline drawer —————

  protected openTimeline(reference: string): void {
    this.timelineReference.set(reference);
  }

  protected closeTimeline(): void {
    this.timelineReference.set(null);
  }

  // ————— Misc helpers —————

  protected monthlyFor(request: CreditRequest): string {
    return formatMad(monthlyPayment(request.amount, request.durationMonths), { decimals: true });
  }

  protected shortEventId(id: string | null | undefined): string {
    if (!id) {
      return '—';
    }
    return id.length > 16 ? `${id.slice(0, 8)}…${id.slice(-4)}` : id;
  }

  protected channelMetricsLabel(metrics: ChannelMetrics): string {
    return `${metrics.total} request${metrics.total === 1 ? '' : 's'}`;
  }

  protected projectionEvents(projection: ProjectionSnapshot | ProjectionStatus | null): number {
    return projection?.eventsProcessed ?? 0;
  }

  @HostListener('document:keydown.escape')
  protected onEscape(): void {
    if (this.selected()) {
      this.closeDecision();
    }
  }

  protected readonly formatMad = formatMad;
  protected readonly formatDateTime = formatDateTime;
  protected readonly formatRelative = formatRelative;
  protected readonly formatDelay = formatDelay;
}
