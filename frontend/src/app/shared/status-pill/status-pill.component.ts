import { Component, computed, input } from '@angular/core';
import { prettyStatus } from '../../core/utils/format';

@Component({
  selector: 'app-status-pill',
  standalone: true,
  template: `
    <span class="status-pill" [class]="'status-pill status-' + tone()">
      <span class="status-dot"></span>{{ label() }}
    </span>
  `,
})
export class StatusPillComponent {
  readonly status = input<string>('PENDING');

  protected readonly tone = computed(() => (this.status() || 'PENDING').toLowerCase());
  protected readonly label = computed(() => {
    const value = this.status();
    if (value === 'ACCEPTED') {
      return 'Accepted';
    }
    if (value === 'REFUSED') {
      return 'Refused';
    }
    if (value === 'PENDING') {
      return 'Pending review';
    }
    return prettyStatus(value);
  });
}
