import { Component, computed, input } from '@angular/core';
import { IconComponent } from '../icon/icon.component';

@Component({
  selector: 'app-channel-badge',
  standalone: true,
  imports: [IconComponent],
  template: `
    <span class="channel-badge" [class.telegram]="isTelegram()" [class.web]="!isTelegram()">
      <app-icon [name]="isTelegram() ? 'telegram' : 'grid'" [size]="12"></app-icon>
      {{ isTelegram() ? 'Telegram' : 'Web' }}
    </span>
  `,
})
export class ChannelBadgeComponent {
  readonly channel = input<string>('WEB');
  protected readonly isTelegram = computed(() => this.channel() === 'TELEGRAM');
}
