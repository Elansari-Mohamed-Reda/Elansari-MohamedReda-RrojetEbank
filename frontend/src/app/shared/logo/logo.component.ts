import { Component, input } from '@angular/core';

@Component({
  selector: 'app-logo',
  standalone: true,
  template: `
    <span class="logo" [class.compact]="compact()" [class.on-dark]="tone() === 'dark'">
      <svg class="logo-mark" viewBox="0 0 44 44" aria-hidden="true">
        <rect width="44" height="44" rx="13" fill="#10243D"></rect>
        <path d="M10 27a12 12 0 0 1 24 0Z" fill="#7DD3FC"></path>
        <rect x="7.5" y="30" width="29" height="3.2" rx="1.6" fill="#F4F8FC"></rect>
        <rect x="13" y="35.4" width="18" height="2.4" rx="1.2" fill="#7DD3FC" opacity=".75"></rect>
        <circle cx="22" cy="15.5" r="2.3" fill="#F4F8FC"></circle>
      </svg>
      <span class="logo-text">
        <span class="logo-name">Lumen<span class="logo-dot">.</span></span>
        <span class="logo-sub">E-BANK</span>
      </span>
    </span>
  `,
  styles: [
    `
      :host { display: inline-flex; }
      .logo { display: inline-flex; align-items: center; gap: 11px; color: var(--ink); }
      .logo-mark { width: 42px; height: 42px; flex: none; filter: drop-shadow(0 6px 14px rgba(16, 36, 61, 0.18)); }
      .logo-text { display: flex; flex-direction: column; line-height: 1; }
      .logo-name { font-family: var(--font-display); font-size: 25px; font-weight: 600; letter-spacing: -0.03em; }
      .logo-dot { color: var(--emerald); }
      .logo-sub { margin-top: 4px; font-size: 9.5px; font-weight: 800; letter-spacing: 0.24em; color: var(--muted); }
      .logo.compact .logo-mark { width: 34px; height: 34px; }
      .logo.compact .logo-name { font-size: 21px; }
      .logo.on-dark { color: var(--paper); }
      .logo.on-dark .logo-dot { color: var(--lime); }
      .logo.on-dark .logo-sub { color: rgba(247, 244, 236, 0.55); }
    `,
  ],
})
export class LogoComponent {
  readonly compact = input<boolean>(false);
  readonly tone = input<'light' | 'dark'>('light');
}
