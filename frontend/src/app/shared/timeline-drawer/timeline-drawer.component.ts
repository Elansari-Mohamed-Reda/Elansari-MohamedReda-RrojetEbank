import { Component, HostListener, OnInit, inject, input, output, signal } from '@angular/core';
import { InsightApiService } from '../../core/api/insight-api.service';
import { RequestTimeline } from '../../core/api/models';
import { apiErrorStatus, apiErrorMessage } from '../../core/api/http-error';
import { ToastService } from '../../core/toast/toast.service';
import { copyText, formatDateTime, formatDelay, formatMad, prettyStatus } from '../../core/utils/format';
import { ChannelBadgeComponent } from '../channel-badge/channel-badge.component';
import { IconComponent } from '../icon/icon.component';
import { StatusPillComponent } from '../status-pill/status-pill.component';

@Component({
  selector: 'app-timeline-drawer',
  standalone: true,
  imports: [IconComponent, StatusPillComponent, ChannelBadgeComponent],
  templateUrl: './timeline-drawer.component.html',
  styleUrl: './timeline-drawer.component.css',
})
export class TimelineDrawerComponent implements OnInit {
  readonly reference = input.required<string>();
  readonly closed = output<void>();

  private readonly insightApi = inject(InsightApiService);
  private readonly toast = inject(ToastService);

  protected readonly loading = signal(true);
  protected readonly timeline = signal<RequestTimeline | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly errorStatus = signal<number | null>(null);

  ngOnInit(): void {
    this.load();
  }

  protected load(): void {
    const reference = this.reference();
    this.loading.set(true);
    this.error.set(null);
    this.errorStatus.set(null);
    this.insightApi.timeline(reference).subscribe({
      next: (timeline) => {
        this.timeline.set(timeline);
        this.loading.set(false);
      },
      error: (err) => {
        this.timeline.set(null);
        this.error.set(apiErrorMessage(err, 'The event timeline is not available yet.'));
        this.errorStatus.set(apiErrorStatus(err));
        this.loading.set(false);
      },
    });
  }

  protected close(): void {
    this.closed.emit();
  }

  protected onBackdrop(): void {
    this.close();
  }

  @HostListener('document:keydown.escape')
  protected onEscape(): void {
    this.close();
  }

  protected eventTitle(type: string): string {
    if (type === 'CREDIT_REQUEST_CREATED') {
      return 'Request deposited';
    }
    if (type === 'CREDIT_REQUEST_DECIDED') {
      return 'Advisor decision recorded';
    }
    return prettyStatus(type);
  }

  protected isDecision(type: string): boolean {
    return type === 'CREDIT_REQUEST_DECIDED';
  }

  protected shortId(id: string | null | undefined): string {
    if (!id) {
      return '—';
    }
    return id.length > 16 ? `${id.slice(0, 8)}…${id.slice(-4)}` : id;
  }

  protected delaySeconds(timeline: RequestTimeline): number | null {
    if (!timeline.decidedAt || !timeline.depositedAt) {
      return null;
    }
    const diff = (new Date(timeline.decidedAt).getTime() - new Date(timeline.depositedAt).getTime()) / 1000;
    return Number.isFinite(diff) ? Math.max(0, diff) : null;
  }

  protected copyEventId(eventId: string): void {
    void copyText(eventId).then((ok) => {
      if (ok) {
        this.toast.info('Event ID copied', eventId);
      }
    });
  }

  protected readonly formatDateTime = formatDateTime;
  protected readonly formatMad = formatMad;
  protected readonly formatDelay = formatDelay;
}
