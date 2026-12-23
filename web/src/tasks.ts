import { ApiError, getJson, requestJson } from './api.ts';

export interface TaskModule {
  moduleId: string;
  moduleVersion: string;
  minSteps: number;
  maxSteps: number;
  maxParts: number;
  maxWorkers: number;
}
export interface CreateJob {
  moduleId: 'pi-midpoint';
  moduleVersion: '1';
  steps: number;
  parts: number;
  maxWorkers: number;
  nodeIds: string[];
}
export interface TaskFailure {
  code: string;
  message: string;
}
export type JobStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED';
export interface Assignment {
  assignmentId: string;
  jobId: string;
  subtaskId: string;
  nodeId: string;
  sessionId: string;
  moduleId: string;
  moduleVersion: string;
  steps: number;
  parts: number;
  partIndex: number;
  startInclusive: number;
  endExclusive: number;
  status: 'ACTIVE' | 'SUCCEEDED' | 'FAILED' | 'ABORTED';
  assignedAt: string;
  receivedAt: string | null;
  sum: number | null;
  elapsedMs: number | null;
  error: TaskFailure | null;
}
export interface Subtask {
  subtaskId: string;
  partIndex: number;
  startInclusive: number;
  endExclusive: number;
  status: 'PENDING' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'ABORTED';
  assignment: Assignment | null;
}
export interface Job extends CreateJob {
  jobId: string;
  status: JobStatus;
  completedParts: number;
  createdAt: string;
  startedAt: string | null;
  finishedAt: string | null;
  result: number | null;
  error: TaskFailure | null;
  subtasks: Subtask[];
}
export interface Worker {
  nodeId: string;
  instanceId: string;
  sessionId: string;
  workerVersion: string;
  moduleId: string;
  moduleVersion: string;
  registeredAt: string;
  lastHeartbeatAt: string;
  state: 'IDLE' | 'BUSY' | 'STALE' | 'STALE_SESSION';
  assignmentId: string | null;
  reason: 'BUSY' | 'ASSIGNMENT_ABORTED' | 'SESSION_EXPIRED' | 'SERVER_RESTARTED' | null;
  heartbeatIntervalSeconds: number;
  sessionTimeoutSeconds: number;
}
export interface Items<T> {
  items: T[];
}
export const getModules = (signal: AbortSignal) =>
  getJson<Items<TaskModule>>('/api/v1/modules', signal);
export const getWorkers = (signal: AbortSignal) =>
  getJson<Items<Worker>>('/api/v1/workers?limit=100', signal);
export const getJobs = (signal: AbortSignal) =>
  getJson<Items<Job>>('/api/v1/jobs?limit=20', signal);
export const getJob = (id: string, signal: AbortSignal) =>
  getJson<Job>(`/api/v1/jobs/${encodeURIComponent(id)}`, signal);
export const createJob = (body: CreateJob, signal: AbortSignal) =>
  requestJson<Job>('/api/v1/jobs', signal, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
export const statusLabels = {
  QUEUED: 'В очереди',
  RUNNING: 'Выполняется',
  SUCCEEDED: 'Завершена',
  FAILED: 'Ошибка',
  PENDING: 'Ожидает',
  ABORTED: 'Прервана',
  ACTIVE: 'Выполняется',
};
export const workerLabels = {
  IDLE: 'Свободен',
  BUSY: 'Занят',
  STALE: 'Нет свежего heartbeat',
  STALE_SESSION: 'Сессия устарела',
};
export const reasonLabels = {
  BUSY: 'Слот занят',
  ASSIGNMENT_ABORTED: 'Назначение прервано; слот ещё занят',
  SESSION_EXPIRED: 'Истёк срок heartbeat',
  SERVER_RESTARTED: 'Сервер перезапущен',
};
export interface JobDraft {
  steps: string;
  parts: string;
  maxWorkers: string;
  nodeIds: string[];
}
export type JobErrors = Partial<Record<keyof JobDraft, string>>;
function integer(raw: string, max: number): number | null {
  if (!/^\d+$/.test(raw.trim())) return null;
  const value = Number(raw.trim());
  return Number.isSafeInteger(value) && value >= 1 && value <= max ? value : null;
}
export function validateJob(
  draft: JobDraft,
  availableNodeIds: string[],
): { errors: JobErrors; value?: CreateJob } {
  const errors: JobErrors = {};
  const steps = integer(draft.steps, 1_000_000_000);
  const parts = integer(draft.parts, Math.min(steps ?? 1_000_000_000, 128));
  const maxWorkers = integer(draft.maxWorkers, 2);
  if (steps === null) errors.steps = 'Введите целое N от 1 до 1 000 000 000';
  if (parts === null) errors.parts = 'Введите целое K от 1 до min(N, 128)';
  if (maxWorkers === null || maxWorkers > draft.nodeIds.length)
    errors.maxWorkers = 'Выберите 1 или 2, не больше числа выбранных узлов';
  if (draft.nodeIds.length < 1 || draft.nodeIds.length > 128)
    errors.nodeIds = 'Выберите от 1 до 128 узлов';
  else if (
    new Set(draft.nodeIds).size !== draft.nodeIds.length ||
    draft.nodeIds.some((id) => !availableNodeIds.includes(id))
  )
    errors.nodeIds = 'Состав узлов изменился. Проверьте выбор';
  if (Object.keys(errors).length) return { errors };
  return {
    errors,
    value: {
      moduleId: 'pi-midpoint',
      moduleVersion: '1',
      steps: steps!,
      parts: parts!,
      maxWorkers: maxWorkers!,
      nodeIds: [...draft.nodeIds],
    },
  };
}
export function taskError(error: unknown): string {
  if (error instanceof ApiError) return `${error.message} (${error.code})`;
  return 'Не удалось получить ответ сервера. Проверьте соединение и обновите данные.';
}
export function submissionError(error: unknown): string {
  // Только явный HTTP-отказ подтверждает неуспех. Потерянный ответ POST неоднозначен.
  return error instanceof ApiError && error.status >= 400 && error.status < 500
    ? taskError(error)
    : `${taskError(error)} Задача могла быть создана. Проверьте список задач перед повторным созданием. Автоматического повтора нет.`;
}
/** Один POST до завершения; stop подавляет поздний ответ и прерывает транспорт. */
export function jobSubmission(
  send: typeof createJob,
  success: (job: Job) => void,
  failure: (error: unknown) => void,
) {
  let active: AbortController | null = null;
  let stopped = false;
  return {
    async submit(value: CreateJob) {
      if (stopped || active) return;
      const controller = new AbortController();
      active = controller;
      try {
        const job = await send(value, controller.signal);
        if (!stopped) success(job);
      } catch (error) {
        if (!stopped) failure(error);
      } finally {
        active = null;
      }
    },
    stop() {
      stopped = true;
      active?.abort();
    },
  };
}
