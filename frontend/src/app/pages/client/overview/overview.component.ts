import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { CreditApiService } from '../../../core/api/credit-api.service';
import { NotificationApiService } from '../../../core/api/notification-api.service';
import { apiErrorMessage } from '../../../core/api/http-error';
import { CreditRequest, NotificationItem, TelegramLinkStatus } from '../../../core/api/models';
import { AuthService } from '../../../core/auth/auth.service';
import {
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
  selector: 'app-overview',
  standalone: true,
  imports: [RouterLink, IconComponent, StatusPillComponent, ChannelBadgeComponent],
  templateUrl: './overview.component.html',
  styleUrl: './overview.component.css',
})
export class OverviewComponent implements OnInit {
  protected readonly auth = inject(AuthService);
  private readonly creditApi = inject(CreditApiService);
  private readonly notificationApi = inject(NotificationApiService);

  protected readonly requests = signal<CreditRequest[] | null>(null);
  protected readonly telegram = signal<TelegramLinkStatus | null>(null);
  protected readonly notifications = signal<NotificationItem[]>([]);
  protected readonly error = signal<string | null>(null);
  protected readonly loading = signal(true);

  protected readonly greeting = computed(() => {
    const hour = new Date().getHours();
    if (hour < 12) {
      return 'Good morning';
    }
    if (hour < 18) {
      return 'Good afternoon';
    }
    return 'Good evening';
  });

  protected readonly total = computed(() => this.requests()?.length ?? 0);
  protected readonly pending = computed(
    () => this.requests()?.filter((request) => request.status === 'PENDING').length ?? 0,
  );
  protected readonly accepted = computed(
    () => this.requests()?.filter((request) => request.status === 'ACCEPTED').length ?? 0,
  );
  protected readonly refused = computed(
    () => this.requests()?.filter((request) => request.status === 'REFUSED').length ?? 0,
  );

  protected readonly recent = computed(() =>
    [...(this.requests() ?? [])]
      .sort((a, b) => new Date(b.depositedAt).getTime() - new Date(a.depositedAt).getTime())
      .slice(0, 4),
  );

  protected readonly latestNotification = computed(() => this.notifications()[0] ?? null);
  protected readonly unreadTotal = computed(() => this.notifications().filter((n) => !n.read).length);

  protected readonly latestPending = computed(
    () =>
      [...(this.requests() ?? [])]
        .filter((request) => request.status === 'PENDING')
        .sort((a, b) => new Date(b.depositedAt).getTime() - new Date(a.depositedAt).getTime())[0] ?? null,
  );

  ngOnInit(): void {
    this.load();
  }

  protected load(): void {
    this.loading.set(true);
    this.error.set(null);
    this.creditApi.listRequests().subscribe({
      next: (requests) => {
        this.requests.set(requests);
        this.loading.set(false);
      },
      error: (err) => {
        this.requests.set([]);
        this.error.set(apiErrorMessage(err, 'Your requests could not be loaded.'));
        this.loading.set(false);
      },
    });
    this.creditApi.getTelegramStatus().subscribe({
      next: (status) => this.telegram.set(status),
      error: () => this.telegram.set(null),
    });
    this.notificationApi.list().subscribe({
      next: (items) => this.notifications.set(items),
      error: () => this.notifications.set([]),
    });
  }

  protected protectionLabel(request: CreditRequest): string {
    const raw = formatMad(monthlyPayment(request.amount, request.durationMonths), { decimals: true });
    return `${raw} / month`;
  }

  protected readonly formatMad = formatMad;
  protected readonly formatDateTime = formatDateTime;
  protected readonly formatRelative = formatRelative;
  protected readonly formatDelay = formatDelay;
}
