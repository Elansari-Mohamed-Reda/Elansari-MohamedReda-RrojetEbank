import { Component, DestroyRef, ElementRef, OnInit, computed, inject, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { timer } from 'rxjs';
import { BotApiService } from '../../../core/api/bot-api.service';
import { CreditApiService } from '../../../core/api/credit-api.service';
import { apiErrorMessage } from '../../../core/api/http-error';
import {
  BotConversationState,
  BotInfo,
  LinkCodeResponse,
  TelegramLinkStatus,
} from '../../../core/api/models';
import { AuthService } from '../../../core/auth/auth.service';
import { ToastService } from '../../../core/toast/toast.service';
import {
  copyText,
  formatCountdown,
  formatDateTime,
  formatRelative,
} from '../../../core/utils/format';
import { IconComponent, IconName } from '../../../shared/icon/icon.component';

interface ChatMessage {
  id: string;
  from: 'user' | 'bot';
  text: string;
  at: string;
}

interface StoredChat {
  messages: ChatMessage[];
  state: BotConversationState;
  lastReference: string | null;
}

interface QuickAction {
  label: string;
  kind: 'send' | 'generate';
  text?: string;
  tone?: 'primary' | 'normal' | 'danger' | 'telegram';
  icon?: IconName;
}

const REFERENCE_PATTERN = /LB-CR-[A-Z0-9]{6}/;

@Component({
  selector: 'app-telegram',
  standalone: true,
  imports: [RouterLink, IconComponent],
  templateUrl: './telegram.component.html',
  styleUrl: './telegram.component.css',
})
export class TelegramComponent implements OnInit {
  protected readonly auth = inject(AuthService);
  private readonly botApi = inject(BotApiService);
  private readonly creditApi = inject(CreditApiService);
  private readonly toast = inject(ToastService);
  private readonly destroyRef = inject(DestroyRef);

  private readonly chatScroll = viewChild<ElementRef<HTMLDivElement>>('chatScroll');

  protected readonly botInfo = signal<BotInfo | null>(null);
  protected readonly telegram = signal<TelegramLinkStatus | null>(null);
  protected readonly linkCode = signal<LinkCodeResponse | null>(null);
  protected readonly generating = signal(false);
  protected readonly confirmUnlink = signal(false);
  protected readonly unlinking = signal(false);

  protected readonly now = signal(Date.now());
  protected readonly chatId = signal('sandbox-client');
  protected readonly messages = signal<ChatMessage[]>([]);
  protected readonly chatState = signal<BotConversationState>('IDLE');
  protected readonly lastReference = signal<string | null>(null);
  protected readonly draft = signal('');
  protected readonly sending = signal(false);
  protected readonly chatReady = signal(false);

  protected readonly linked = computed(() => !!this.telegram()?.linked);
  protected readonly botUsername = computed(() => this.botInfo()?.botUsername ?? 'LumenEBankBot');
  protected readonly remainingSeconds = computed(() => {
    const code = this.linkCode();
    if (!code) {
      return 0;
    }
    const expiresAt = new Date(code.expiresAt).getTime();
    if (!Number.isFinite(expiresAt)) {
      return 0;
    }
    return Math.max(0, Math.ceil((expiresAt - this.now()) / 1000));
  });
  protected readonly codeExpired = computed(() => !!this.linkCode() && this.remainingSeconds() <= 0);
  protected readonly countdownLabel = computed(() => formatCountdown(this.remainingSeconds()));
  protected readonly botModeLabel = computed(() => {
    const info = this.botInfo();
    if (!info) {
      return 'Checking bot…';
    }
    return info.telegramPollingEnabled ? 'Telegram polling + Sandbox' : 'Telegram Sandbox';
  });
  protected readonly stateLabel = computed(() => {
    switch (this.chatState()) {
      case 'AWAITING_AMOUNT':
        return 'Collecting amount';
      case 'AWAITING_DURATION':
        return 'Collecting duration';
      case 'AWAITING_CONFIRMATION':
        return 'Awaiting confirmation';
      default:
        return 'Ready';
    }
  });

  protected readonly quickActions = computed<QuickAction[]>(() => {
    const state = this.chatState();
    const linked = this.linked();
    const actions: QuickAction[] = [];

    if (!linked) {
      const code = this.linkCode();
      if (code && !this.codeExpired()) {
        actions.push({
          label: `Link this chat with ${code.code}`,
          kind: 'send',
          text: `/link ${code.code}`,
          tone: 'primary',
          icon: 'link',
        });
      } else {
        actions.push({
          label: code ? 'Regenerate link code' : 'Generate a link code',
          kind: 'generate',
          tone: 'primary',
          icon: 'link',
        });
      }
      actions.push({ label: 'Send /start', kind: 'send', text: '/start', icon: 'telegram' });
      actions.push({ label: '/help', kind: 'send', text: '/help', icon: 'info' });
      return actions;
    }

    switch (state) {
      case 'AWAITING_AMOUNT':
        for (const amount of [15000, 25000, 40000, 60000]) {
          actions.push({ label: `${amount.toLocaleString('en-US')} MAD`, kind: 'send', text: String(amount) });
        }
        actions.push({ label: 'CANCEL', kind: 'send', text: 'CANCEL', tone: 'danger' });
        break;
      case 'AWAITING_DURATION':
        for (const months of [12, 24, 36, 48, 60]) {
          actions.push({ label: `${months} months`, kind: 'send', text: String(months) });
        }
        actions.push({ label: 'CANCEL', kind: 'send', text: 'CANCEL', tone: 'danger' });
        break;
      case 'AWAITING_CONFIRMATION':
        actions.push({ label: 'CONFIRM', kind: 'send', text: 'CONFIRM', tone: 'primary', icon: 'check' });
        actions.push({ label: 'CANCEL', kind: 'send', text: 'CANCEL', tone: 'danger', icon: 'x' });
        break;
      default:
        actions.push({ label: 'APPLY — start a request', kind: 'send', text: 'APPLY', tone: 'primary', icon: 'plus' });
        if (this.lastReference()) {
          actions.push({
            label: `Status ${this.lastReference()}`,
            kind: 'send',
            text: `/status ${this.lastReference()}`,
            icon: 'search',
          });
        }
        actions.push({ label: '/help', kind: 'send', text: '/help', icon: 'info' });
        break;
    }
    return actions;
  });

  ngOnInit(): void {
    this.botApi.info().subscribe({
      next: (info) => this.botInfo.set(info),
      error: () => this.botInfo.set(null),
    });

    this.initChat();
    this.refreshStatus(false);

    timer(0, 1000)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.now.set(Date.now()));

    timer(4000, 5000)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        if (!this.linked()) {
          this.refreshStatus(true);
        }
      });
  }

  protected generateCode(): void {
    if (this.generating()) {
      return;
    }
    this.generating.set(true);
    this.creditApi.createTelegramLinkCode().subscribe({
      next: (code) => {
        this.linkCode.set(code);
        this.generating.set(false);
        this.toast.info(
          'One-time link code generated',
          `Send /link ${code.code} from Telegram, or use the quick action in the chat.`,
        );
        this.scrollToBottom();
      },
      error: (err) => {
        this.generating.set(false);
        this.toast.error('Could not generate a link code', apiErrorMessage(err));
      },
    });
  }

  protected refreshStatus(silent: boolean): void {
    this.creditApi.getTelegramStatus().subscribe({
      next: (status) => {
        const wasLinked = this.linked();
        this.telegram.set(status);
        if (status.linked && !wasLinked) {
          this.linkCode.set(null);
          this.confirmUnlink.set(false);
          if (silent) {
            this.toast.success('Telegram linked', `${status.chatLabel ?? 'Telegram chat'} is now bound to your E-Bank identity.`);
          }
          this.scrollToBottom();
        }
      },
      error: (err) => {
        if (!silent) {
          this.telegram.set({ linked: false });
          this.toast.error('Could not read Telegram link status', apiErrorMessage(err));
        }
      },
    });
  }

  protected askUnlink(): void {
    this.confirmUnlink.set(true);
  }

  protected cancelUnlink(): void {
    this.confirmUnlink.set(false);
  }

  protected unlink(): void {
    if (this.unlinking()) {
      return;
    }
    this.unlinking.set(true);
    this.creditApi.unlinkTelegram().subscribe({
      next: () => {
        this.unlinking.set(false);
        this.confirmUnlink.set(false);
        this.telegram.set({ linked: false });
        this.linkCode.set(null);
        this.toast.info('Telegram unlinked', 'This chat can no longer submit requests under your identity.');
      },
      error: (err) => {
        this.unlinking.set(false);
        this.toast.error('Could not unlink Telegram', apiErrorMessage(err));
      },
    });
  }

  protected onDraftInput(event: Event): void {
    this.draft.set((event.target as HTMLInputElement).value);
  }

  protected onSubmit(event: Event): void {
    event.preventDefault();
    this.sendDraft();
  }

  protected sendDraft(): void {
    const text = this.draft().trim();
    if (!text || this.sending()) {
      return;
    }
    this.draft.set('');
    this.deliver(text, true);
  }

  protected runQuick(action: QuickAction): void {
    if (action.kind === 'generate') {
      this.generateCode();
      return;
    }
    if (action.text) {
      this.deliver(action.text, true);
    }
  }

  protected copy(label: string, value: string): void {
    void copyText(value).then((ok) => {
      if (ok) {
        this.toast.info(`${label} copied`, value);
      }
    });
  }

  protected resetSandbox(): void {
    if (this.sending()) {
      return;
    }
    this.messages.set([]);
    this.chatState.set('IDLE');
    this.lastReference.set(null);
    this.saveHistory();
    this.scrollToBottom();
    this.deliver('/start', true);
  }

  protected stepLabel(state: BotConversationState): string {
    switch (state) {
      case 'AWAITING_AMOUNT':
        return 'Amount';
      case 'AWAITING_DURATION':
        return 'Duration';
      case 'AWAITING_CONFIRMATION':
        return 'Confirm';
      default:
        return 'Idle';
    }
  }

  protected isConfirmStep(): boolean {
    return this.chatState() === 'AWAITING_CONFIRMATION';
  }

  protected readonly formatDateTime = formatDateTime;
  protected readonly formatRelative = formatRelative;
  protected readonly formatCountdown = formatCountdown;

  // ————— Chat internals —————

  private initChat(): void {
    const sub = this.auth.profile()?.sub || 'client';
    const chatId = `sandbox-${sub.slice(0, 8)}`;
    this.chatId.set(chatId);

    try {
      const raw = window.localStorage.getItem(this.historyKey(chatId));
      if (raw) {
        const stored = JSON.parse(raw) as StoredChat;
        if (Array.isArray(stored.messages) && stored.messages.length > 0) {
          this.messages.set(stored.messages);
          this.chatState.set(stored.state ?? 'IDLE');
          this.lastReference.set(stored.lastReference ?? null);
          this.chatReady.set(true);
          this.scrollToBottom();
          return;
        }
      }
    } catch {
      // ignore unreadable local history and start a fresh chat
    }
    this.chatReady.set(true);
    this.deliver('/start', true);
  }

  private deliver(rawText: string, addUserBubble: boolean): void {
    const text = rawText.trim();
    if (!text || this.sending()) {
      return;
    }
    if (addUserBubble) {
      this.addMessage('user', text);
    }
    this.sending.set(true);
    this.scrollToBottom();
    this.botApi.send(this.chatId(), text).subscribe({
      next: (response) => {
        const replies = response.replies ?? [];
        for (const reply of replies) {
          this.addMessage('bot', reply);
        }
        this.chatState.set(response.state);
        const submitted = replies.some((reply) => /credit request submitted/i.test(reply));
        if (submitted) {
          const match = replies.join('\n').match(REFERENCE_PATTERN);
          if (match) {
            this.lastReference.set(match[0]);
            this.toast.success(
              'Credit request submitted via Telegram',
              `Reference ${match[0]} was created through MCP with channel TELEGRAM.`,
            );
          }
        }
        const linkedNow = replies.some((reply) => /linked!/i.test(reply));
        if (linkedNow) {
          this.linkCode.set(null);
        }
        this.sending.set(false);
        this.saveHistory();
        this.scrollToBottom();
        this.refreshStatus(true);
      },
      error: (err) => {
        const message = apiErrorMessage(err, 'The bot service is temporarily unavailable. Please try again.');
        this.addMessage('bot', `⚠️ ${message}`);
        this.sending.set(false);
        this.saveHistory();
        this.scrollToBottom();
      },
    });
  }

  private addMessage(from: 'user' | 'bot', text: string): void {
    const message: ChatMessage = {
      id: this.uid(),
      from,
      text,
      at: new Date().toISOString(),
    };
    this.messages.update((messages) => [...messages, message]);
    this.saveHistory();
    this.scrollToBottom();
  }

  private saveHistory(): void {
    const payload: StoredChat = {
      messages: this.messages(),
      state: this.chatState(),
      lastReference: this.lastReference(),
    };
    try {
      window.localStorage.setItem(this.historyKey(this.chatId()), JSON.stringify(payload));
    } catch {
      // storage can be unavailable in private mode; the chat still works in memory
    }
  }

  private historyKey(chatId: string): string {
    return `lumen.sandbox.history.${chatId}`;
  }

  private uid(): string {
    if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
      return crypto.randomUUID();
    }
    return `${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
  }

  private scrollToBottom(): void {
    window.setTimeout(() => {
      const element = this.chatScroll()?.nativeElement;
      if (element && typeof element.scrollTo === 'function') {
        element.scrollTo({ top: element.scrollHeight, behavior: 'smooth' });
      }
    }, 60);
  }
}
