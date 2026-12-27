import { Component, DestroyRef, OnInit, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { forkJoin, timer } from 'rxjs';
import { apiErrorMessage } from '../../../core/api/http-error';
import { InsightApiService } from '../../../core/api/insight-api.service';
import { EventLogItem, ProjectionStatus } from '../../../core/api/models';
import { ToastService } from '../../../core/toast/toast.service';
import { copyText, formatDateTime, formatRelative } from '../../../core/utils/format';
import { ChannelBadgeComponent } from '../../../shared/channel-badge/channel-badge.component';
import { IconComponent } from '../../../shared/icon/icon.component';
import { TimelineDrawerComponent } from '../../../shared/timeline-drawer/timeline-drawer.component';

type TypeFilter = 'ALL' | 'CREDIT_REQUEST_CREATED' | 'CREDIT_REQUEST_DECIDED';
type ChannelFilter = 'ALL' | 'WEB' | 'TELEGRAM';

@Component({
  selector: 'app-advisor-events',
  standalone: true,
  imports: [RouterLink, IconComponent, ChannelBadgeComponent, TimelineDrawerComponent],
  templateUrl: './events.component.html',
  styleUrl: './events.component.css',
})
export class EventsComponent implements OnInit {
  private readonly insightApi = inject(InsightApiService);
  private readonly toast = inject(ToastService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly events = signal<EventLogItem[] | null>(null);
  protected readonly status = signal<ProjectionStatus | null>(null);
  protected readonly loading = signal(true);
  protected readonly refreshing = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly lastUpdated = signal<Date | null>(null);

  protected readonly limit = signal(50);
  protected readonly autoRefresh = signal(true);
  protected readonly limitOptions = [25, 50, 100];

  protected readonly typeFilter = signal<TypeFilter>('ALL');
  protected readonly channelFilter = signal<ChannelFilter>('ALL');
  protected readonly search = signal('');

  protected readonly timelineReference = signal<string | null>(null);

  protected readonly typeOptions: Array<{ id: TypeFilter; label: string }> = [
    { id: 'ALL', label: 'All events' },
    { id: 'CREDIT_REQUEST_CREATED', label: 'Created' },
    { id: 'CREDIT_REQUEST_DECIDED', label: 'Decided' },
  ];

  protected readonly counts = computed(() => {
    const list = this.events() ?? [];
    const created = list.filter((event) => event.eventType === 'CREDIT_REQUEST_CREATED').length;
    const decided = list.filter((event) => event.eventType === 'CREDIT_REQUEST_DECIDED').length;
    const telegram = list.filter((event) => event.channel === 'TELEGRAM').length;
    return { total: list.length, created, decided, telegram, web: list.length - telegram };
  });

  protected readonly filtered = computed(() => {
    const type = this.typeFilter();
    const channel = this.channelFilter();
    const query = this.search().trim().toLowerCase();
    return (this.events() ?? []).filter((event) => {
      if (type !== 'ALL' && event.eventType !== type) {
        return false;
      }
      if (channel !== 'ALL' && event.channel !== channel) {
        return false;
      }
      if (query) {
        const haystack = `${event.reference} ${event.eventId} ${event.kafkaKey} ${event.projectedStatus}`.toLowerCase();
        if (!haystack.includes(query)) {
          return false;
        }
      }
      return true;
    });
  });

  protected readonly latestReceivedAt = computed(() => {
    const list = this.events() ?? [];
    if (list.length === 0) {
      return null;
    }
    return list[0]?.receivedAt ?? null;
  });

  ngOnInit(): void {
    this.load(false);

    timer(5000, 5000)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        if (this.autoRefresh() && !document.hidden) {
          this.load(true);
        }
      });
  }

  protected load(silent: boolean): void {
    if (silent) {
      this.refreshing.set(true);
    } else {
      this.loading.set(true);
    }
    forkJoin({
      events: this.insightApi.recentEvents(this.limit()),
      status: this.insightApi.status(),
    }).subscribe({
      next: ({ events, status }) => {
        this.events.set(events);
        this.status.set(status);
        this.error.set(null);
        this.lastUpdated.set(new Date());
        this.loading.set(false);
        this.refreshing.set(false);
      },
      error: (err) => {
        this.error.set(
          apiErrorMessage(err, 'The Kafka event ledger could not be loaded from the insight service.'),
        );
        this.loading.set(false);
        this.refreshing.set(false);
      },
    });
  }

  protected setLimit(value: number): void {
    if (this.limit() === value) {
      return;
    }
    this.limit.set(value);
    this.load(this.events() !== null);
  }

  protected toggleAuto(): void {
    this.autoRefresh.update((enabled) => !enabled);
  }

  protected setTypeFilter(filter: TypeFilter): void {
    this.typeFilter.set(filter);
  }

  protected setChannelFilter(filter: ChannelFilter): void {
    this.channelFilter.set(filter);
  }

  protected onSearch(event: Event): void {
    this.search.set((event.target as HTMLInputElement).value);
  }

  protected clearFilters(): void {
    this.typeFilter.set('ALL');
    this.channelFilter.set('ALL');
    this.search.set('');
  }

  protected openTimeline(reference: string): void {
    if (!reference) {
      return;
    }
    this.timelineReference.set(reference);
  }

  protected closeTimeline(): void {
    this.timelineReference.set(null);
  }

  protected copy(label: string, value: string): void {
    void copyText(value).then((ok) => {
      if (ok) {
        this.toast.info(`${label} copied`, value);
      }
    });
  }

  protected eventTypeLabel(type: string): string {
    if (type === 'CREDIT_REQUEST_CREATED') {
      return 'Request created';
    }
    if (type === 'CREDIT_REQUEST_DECIDED') {
      return 'Request decided';
    }
    return type;
  }

  protected shortId(value: string | null | undefined): string {
    if (!value) {
      return '—';
    }
    return value.length > 14 ? `${value.slice(0, 8)}…${value.slice(-4)}` : value;
  }

  protected readonly formatDateTime = formatDateTime;
  protected readonly formatRelative = formatRelative;
}
