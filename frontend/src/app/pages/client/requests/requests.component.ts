import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { CreditApiService } from '../../../core/api/credit-api.service';
import { apiErrorMessage } from '../../../core/api/http-error';
import { CreditChannel, CreditRequest, CreditStatus } from '../../../core/api/models';
import { ToastService } from '../../../core/toast/toast.service';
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

type StatusFilter = CreditStatus | 'ALL';
type ChannelFilter = CreditChannel | 'ALL';

@Component({
  selector: 'app-requests',
  standalone: true,
  imports: [RouterLink, IconComponent, StatusPillComponent, ChannelBadgeComponent],
  templateUrl: './requests.component.html',
  styleUrl: './requests.component.css',
})
export class RequestsComponent implements OnInit {
  private readonly creditApi = inject(CreditApiService);
  private readonly toast = inject(ToastService);

  protected readonly requests = signal<CreditRequest[] | null>(null);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);
  protected readonly refreshing = signal(false);

  protected readonly statusFilter = signal<StatusFilter>('ALL');
  protected readonly channelFilter = signal<ChannelFilter>('ALL');
  protected readonly search = signal('');

  protected readonly counts = computed(() => {
    const list = this.requests() ?? [];
    return {
      ALL: list.length,
      PENDING: list.filter((r) => r.status === 'PENDING').length,
      ACCEPTED: list.filter((r) => r.status === 'ACCEPTED').length,
      REFUSED: list.filter((r) => r.status === 'REFUSED').length,
    };
  });

  protected readonly filtered = computed(() => {
    const list = [...(this.requests() ?? [])].sort(
      (a, b) => new Date(b.depositedAt).getTime() - new Date(a.depositedAt).getTime(),
    );
    const status = this.statusFilter();
    const channel = this.channelFilter();
    const term = this.search().trim().toLowerCase();
    return list.filter((request) => {
      if (status !== 'ALL' && request.status !== status) {
        return false;
      }
      if (channel !== 'ALL' && request.channel !== channel) {
        return false;
      }
      if (term && !request.reference.toLowerCase().includes(term)) {
        return false;
      }
      return true;
    });
  });

  protected readonly hasActiveFilters = computed(
    () => this.statusFilter() !== 'ALL' || this.channelFilter() !== 'ALL' || this.search().trim().length > 0,
  );

  protected readonly statusTabs: Array<{ id: StatusFilter; label: string }> = [
    { id: 'ALL', label: 'All requests' },
    { id: 'PENDING', label: 'Pending' },
    { id: 'ACCEPTED', label: 'Accepted' },
    { id: 'REFUSED', label: 'Refused' },
  ];

  ngOnInit(): void {
    this.load(false);
  }

  protected load(silent: boolean): void {
    if (silent) {
      this.refreshing.set(true);
    } else {
      this.loading.set(true);
    }
    this.error.set(null);
    this.creditApi.listRequests().subscribe({
      next: (requests) => {
        this.requests.set(requests);
        this.loading.set(false);
        this.refreshing.set(false);
        if (silent) {
          this.toast.info('Requests refreshed', `${requests.length} request${requests.length === 1 ? '' : 's'} in your space.`);
        }
      },
      error: (err) => {
        this.error.set(apiErrorMessage(err, 'Your requests could not be loaded.'));
        this.loading.set(false);
        this.refreshing.set(false);
        if (this.requests() === null) {
          this.requests.set([]);
        }
      },
    });
  }

  protected setStatus(status: StatusFilter): void {
    this.statusFilter.set(status);
  }

  protected setChannel(channel: ChannelFilter): void {
    this.channelFilter.set(channel);
  }

  protected onSearch(event: Event): void {
    this.search.set((event.target as HTMLInputElement).value);
  }

  protected resetFilters(): void {
    this.statusFilter.set('ALL');
    this.channelFilter.set('ALL');
    this.search.set('');
  }

  protected monthlyFor(request: CreditRequest): string {
    return formatMad(monthlyPayment(request.amount, request.durationMonths), { decimals: true });
  }

  protected readonly formatMad = formatMad;
  protected readonly formatDateTime = formatDateTime;
  protected readonly formatRelative = formatRelative;
  protected readonly formatDelay = formatDelay;
}
