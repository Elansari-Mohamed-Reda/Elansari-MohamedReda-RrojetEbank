export type CreditStatus = 'PENDING' | 'ACCEPTED' | 'REFUSED';
export type CreditChannel = 'WEB' | 'TELEGRAM';
export type Decision = 'ACCEPTED' | 'REFUSED';

export interface CreditRequest {
  reference: string;
  status: CreditStatus;
  channel: CreditChannel;
  amount: number;
  durationMonths: number;
  clientUsername: string;
  depositedAt: string;
  decidedAt?: string | null;
  decidedBy?: string | null;
  decisionReason?: string | null;
  decisionDelaySeconds?: number | null;
}

export interface CreateCreditRequestPayload {
  amount: number;
  durationMonths: number;
}

export interface DecisionPayload {
  decision: Decision;
  reason: string;
}

export interface LinkCodeResponse {
  code: string;
  expiresAt: string;
  botUsername: string;
  deepLink: string;
  ttlSeconds: number;
}

export interface TelegramLinkStatus {
  linked: boolean;
  chatLabel?: string | null;
  linkedAt?: string | null;
}

export interface NotificationItem {
  id: string;
  eventId: string;
  reference: string;
  decision: Decision;
  title: string;
  message: string;
  reason: string;
  createdAt: string;
  read: boolean;
  readAt?: string | null;
}

export interface ChannelMetrics {
  total: number;
  pending: number;
  accepted: number;
  refused: number;
}

export interface ProjectionSnapshot {
  eventsProcessed: number;
  requestsProjected: number;
  duplicateEventsIgnored: number;
  lastEventAt?: string | null;
  lastProcessedAt?: string | null;
  consumerGroup: string;
  topic: string;
}

export interface DashboardResponse {
  generatedAt: string;
  from?: string | null;
  to?: string | null;
  total: number;
  pending: number;
  accepted: number;
  refused: number;
  processed: number;
  averageDecisionDelaySeconds?: number | null;
  byChannel: Record<string, ChannelMetrics>;
  projection: ProjectionSnapshot;
}

export interface EventLogItem {
  eventId: string;
  eventType: string;
  reference: string;
  kafkaKey: string;
  channel: string;
  eventTimestamp: string;
  receivedAt: string;
  projectedStatus: string;
}

export interface TimelineEvent {
  eventId: string;
  eventType: string;
  occurredAt: string;
  receivedAt: string;
  status: string;
  summary: string;
}

export interface RequestTimeline {
  reference: string;
  clientUsername: string;
  channel: string;
  amount: number;
  durationMonths: number;
  status: string;
  depositedAt: string;
  decidedAt?: string | null;
  decidedBy?: string | null;
  decisionReason?: string | null;
  events: TimelineEvent[];
}

export interface ProjectionStatus {
  eventsProcessed: number;
  requestsProjected: number;
  duplicateEventsIgnored: number;
  lastEventAt?: string | null;
  lastProcessedAt?: string | null;
  consumerGroup: string;
  topic: string;
}

export interface BotInfo {
  service: string;
  botUsername: string;
  mode: string;
  telegramPollingEnabled: boolean;
  sandboxEnabled: boolean;
  transport: string;
  commands: string[];
}

export type BotConversationState = 'IDLE' | 'AWAITING_AMOUNT' | 'AWAITING_DURATION' | 'AWAITING_CONFIRMATION';

export interface SimulatorReply {
  chatId: string;
  replies: string[];
  state: BotConversationState;
  repliedAt: string;
}

export interface ApiErrorBody {
  timestamp?: string;
  status?: number;
  code?: string;
  message?: string;
  fieldErrors?: Record<string, string>;
}
