import { useEffect, useRef, useState } from 'react';
import { Link as RouterLink, useNavigate, useParams } from 'react-router-dom';
import {
  Alert,
  Box,
  Button,
  Checkbox,
  Chip,
  FormControlLabel,
  FormHelperText,
  LinearProgress,
  Link,
  MenuItem,
  Paper,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  TextField,
  Typography,
} from '@mui/material';
import { getNodes } from './api.ts';
import type { NodeList } from './model.ts';
import { dateTime, elapsedText, serverNow } from './format.ts';
import { useMonotonicTick } from './AnalysisPanels.tsx';
import { effectiveNode } from './presentation.ts';
import { querySummary } from './polling.ts';
import type { QueryState } from './polling.ts';
import { useLiveQuery } from './useLiveQuery.ts';
import {
  createJob,
  getJob,
  getJobs,
  getModules,
  getWorkers,
  jobSubmission,
  reasonLabels,
  statusLabels,
  submissionError,
  taskError,
  validateJob,
  workerLabels,
} from './tasks.ts';
import type { Items, Job, JobDraft, Worker } from './tasks.ts';

interface TasksShared {
  auto: boolean;
  report: (status: ReturnType<typeof querySummary>) => void;
  refreshRef: React.RefObject<() => void>;
}
function useTaskReport(
  shared: TasksShared,
  key: string,
  queries: QueryState<unknown>[],
  refresh: () => void,
) {
  shared.refreshRef.current = refresh;
  const status = querySummary(queries);
  useEffect(
    () => shared.report(status),
    [shared.report, key, status.loading, status.error, status.confirmedMonotonic],
  );
}
function QueryNotice<T>({ query, name }: { query: QueryState<T>; name: string }) {
  return (
    <>
      {query.error != null && (
        <Alert severity="error" sx={{ my: 1 }}>
          {name}: {taskError(query.error)}{' '}
          {query.data ? 'Показаны прежние данные; их актуальность не подтверждена.' : ''}
        </Alert>
      )}
      {query.loading && (
        <Typography role="status" variant="body2" sx={{ my: 1 }}>
          {name}: загрузка…
        </Typography>
      )}
    </>
  );
}
function Status({ status }: { status: keyof typeof statusLabels }) {
  return (
    <Chip
      size="small"
      label={statusLabels[status] ?? status}
      color={
        status === 'SUCCEEDED'
          ? 'success'
          : status === 'FAILED'
            ? 'error'
            : status === 'RUNNING'
              ? 'primary'
              : 'default'
      }
    />
  );
}
function Progress({ job }: { job: Job }) {
  return (
    <Box sx={{ my: 1 }}>
      <Typography variant="body2">
        Успешные части: {job.completedParts} / {job.parts}
      </Typography>
      <LinearProgress
        aria-label="Доля успешных частей"
        variant="determinate"
        value={(100 * job.completedParts) / job.parts}
        sx={{ mt: 1, height: 6, borderRadius: 1 }}
      />
    </Box>
  );
}
function Times({ job }: { job: Job }) {
  const total = job.finishedAt ? Date.parse(job.finishedAt) - Date.parse(job.createdAt) : null;
  return (
    <Typography variant="body2" color="text.secondary">
      Создана: {dateTime(job.createdAt)} · Начало: {dateTime(job.startedAt)} · Завершение:{' '}
      {dateTime(job.finishedAt)}
      {total !== null && ` · Полное серверное время: ${total} мс`}
    </Typography>
  );
}
function NodeAvailability({
  nodes,
  workers,
}: {
  nodes: ReturnType<typeof useLiveQuery<NodeList>>;
  workers: ReturnType<typeof useLiveQuery<Items<Worker>>>;
}) {
  const tick = useMonotonicTick();
  const now = nodes.data
    ? serverNow(nodes.data.evaluatedAt, nodes.confirmedMonotonic ?? tick, tick)
    : 0;
  return (
    <>
      <QueryNotice query={nodes} name="Узлы" />
      <QueryNotice query={workers} name="Исполнители" />
      {nodes.data?.items.length === 0 && (
        <Alert severity="info">
          Узлов пока нет. Запустите сборщик метрик на нужном компьютере.
        </Alert>
      )}
      {workers.data?.items.length === 0 && (
        <Alert severity="info" sx={{ my: 1 }}>
          Исполнители не зарегистрированы. Созданная задача может оставаться в очереди.
        </Alert>
      )}
      {workers.data && (
        <Typography variant="body2" color="text.secondary" sx={{ my: 1 }}>
          Состояние исполнителей при последнем обновлении,{' '}
          {workers.confirmedMonotonic === undefined
            ? '—'
            : elapsedText(tick - workers.confirmedMonotonic)}
          . Свободный слот не подтверждает полный ресурсный допуск.
          {workers.data.items.length === 100 &&
            ' Показаны первые 100 исполнителей; остальные могут не попасть в список.'}
        </Typography>
      )}
      {nodes.data && (
        <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', md: '1fr 1fr' }, gap: 1 }}>
          {nodes.data.items.map((raw) => {
            const node = effectiveNode(raw, now, nodes.data!.staleAfterSeconds);
            const worker = workers.data?.items.find((w) => w.nodeId === node.nodeId);
            return (
              <Box key={node.nodeId} sx={{ p: 1.5, bgcolor: 'action.hover', borderRadius: 1 }}>
                <Link component={RouterLink} to={`/nodes/${node.nodeId}`}>
                  {node.info.hostname}
                </Link>
                <Typography variant="body2">
                  Метрики:{' '}
                  {nodes.error
                    ? 'нет подтверждения'
                    : { fresh: 'свежие', stale: 'устарели', no_data: 'ещё нет' }[node.freshness]}
                </Typography>
                <Typography variant="body2">
                  Исполнитель при обновлении:{' '}
                  {workers.error
                    ? 'нет подтверждения'
                    : !workers.data
                      ? 'загрузка'
                      : worker
                        ? workerLabels[worker.state]
                        : workers.data.items.length === 100
                          ? 'не найден в первых 100'
                          : 'не зарегистрирован'}
                </Typography>
                {worker && (
                  <Typography variant="caption" component="p" color="text.secondary">
                    Версия {worker.workerVersion} · {worker.moduleId} v{worker.moduleVersion} ·
                    Heartbeat: {dateTime(worker.lastHeartbeatAt)}
                    {worker.reason && ` · ${reasonLabels[worker.reason] ?? worker.reason}`}
                  </Typography>
                )}
              </Box>
            );
          })}
        </Box>
      )}
    </>
  );
}
function CreateTask({
  nodes,
  modules,
  created,
  checkList,
  listLoading,
}: {
  nodes: ReturnType<typeof useLiveQuery<NodeList>>;
  modules: ReturnType<typeof useLiveQuery<Awaited<ReturnType<typeof getModules>>>>;
  created: (job: Job) => void;
  checkList: () => void;
  listLoading: boolean;
}) {
  const [draft, setDraft] = useState<JobDraft>({
    steps: '1000000',
    parts: '8',
    maxWorkers: '1',
    nodeIds: [],
  });
  const [touched, setTouched] = useState<Record<string, boolean>>({});
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string>();
  const sender = useRef<ReturnType<typeof jobSubmission> | null>(null);
  const createdRef = useRef(created);
  createdRef.current = created;
  useEffect(() => {
    const current = jobSubmission(
      createJob,
      (job) => {
        setPending(false);
        createdRef.current(job);
      },
      (error) => {
        setPending(false);
        setError(submissionError(error));
      },
    );
    sender.current = current;
    return () => current.stop();
  }, []);
  const parsed = validateJob(draft, nodes.data?.items.map((n) => n.nodeId) ?? []);
  const supported = modules.data?.items.some(
    (m) => m.moduleId === 'pi-midpoint' && m.moduleVersion === '1',
  );
  const ready =
    supported && !modules.error && nodes.data && !nodes.error && nodes.data.items.length > 0;
  const fieldError = (name: keyof JobDraft) => (touched[name] ? parsed.errors[name] : undefined);
  return (
    <Paper
      component="section"
      variant="outlined"
      sx={{ p: { xs: 2, md: 3 }, mb: 3 }}
      aria-labelledby="create-title"
    >
      <Typography id="create-title" variant="h5" component="h2" sx={{ mb: 1 }}>
        Новая задача
      </Typography>
      <Typography variant="body2" sx={{ mb: 2 }}>
        Интеграл 4/(1+x²) на [0, 1] методом средних прямоугольников. Ориентир — π. Модуль
        pi-midpoint, версия 1.
      </Typography>
      <QueryNotice query={modules} name="Вычислительный модуль" />
      {modules.data && !supported && (
        <Alert severity="error">Сервер не предлагает модуль pi-midpoint версии 1.</Alert>
      )}
      <Box
        component="form"
        noValidate
        onSubmit={(event) => {
          event.preventDefault();
          setTouched({ steps: true, parts: true, maxWorkers: true, nodeIds: true });
          if (!parsed.value || !ready || pending) return;
          setError(undefined);
          setPending(true);
          void sender.current?.submit(parsed.value);
        }}
      >
        <Stack direction={{ xs: 'column', sm: 'row' }} sx={{ gap: 2, mb: 2 }}>
          {(['steps', 'parts'] as const).map((name) => (
            <TextField
              key={name}
              fullWidth
              label={name === 'steps' ? 'Число шагов N' : 'Число частей K'}
              value={draft[name]}
              disabled={pending}
              onChange={(event) => setDraft((d) => ({ ...d, [name]: event.target.value }))}
              onBlur={() => setTouched((t) => ({ ...t, [name]: true }))}
              error={!!fieldError(name)}
              helperText={
                fieldError(name) ??
                (name === 'steps' ? 'Целое от 1 до 1 000 000 000' : 'Целое от 1 до min(N, 128)')
              }
              slotProps={{ htmlInput: { inputMode: 'numeric' } }}
            />
          ))}
          <TextField
            select
            fullWidth
            label="Одновременно исполнителей"
            value={draft.maxWorkers}
            disabled={pending}
            onChange={(event) => {
              setDraft((d) => ({ ...d, maxWorkers: event.target.value }));
              setTouched((t) => ({ ...t, maxWorkers: true }));
            }}
            error={!!fieldError('maxWorkers')}
            helperText={fieldError('maxWorkers') ?? 'Не больше числа выбранных узлов'}
          >
            <MenuItem value="1">1 исполнитель</MenuItem>
            <MenuItem value="2">2 исполнителя</MenuItem>
          </TextField>
        </Stack>
        <Box
          component="fieldset"
          aria-describedby="nodes-help"
          sx={{
            m: 0,
            mb: 2,
            p: 2,
            border: '1px solid',
            borderColor: fieldError('nodeIds') ? 'error.main' : 'divider',
            borderRadius: 1,
          }}
        >
          <Typography component="legend">Узлы для выполнения</Typography>
          {!nodes.data && (
            <Typography variant="body2">
              {nodes.error
                ? 'Список узлов недоступен. Обновите данные.'
                : 'Список узлов загружается с сервера.'}
            </Typography>
          )}
          {nodes.data?.items.length === 0 && (
            <Typography variant="body2">Выбор недоступен: узлы ещё не зарегистрированы.</Typography>
          )}
          {nodes.data?.items.map((node) => (
            <FormControlLabel
              key={node.nodeId}
              sx={{ mr: 3 }}
              label={`${node.info.hostname} · ${node.info.os} · ${node.nodeId.slice(0, 8)}`}
              control={
                <Checkbox
                  checked={draft.nodeIds.includes(node.nodeId)}
                  disabled={pending || !!nodes.error}
                  onChange={(_, checked) => {
                    setTouched((t) => ({ ...t, nodeIds: true, maxWorkers: true }));
                    setDraft((d) => ({
                      ...d,
                      nodeIds: checked
                        ? [...d.nodeIds, node.nodeId]
                        : d.nodeIds.filter((id) => id !== node.nodeId),
                    }));
                  }}
                />
              }
            />
          ))}
          <FormHelperText id="nodes-help" error={!!fieldError('nodeIds')}>
            {fieldError('nodeIds') ??
              'Выберите компьютеры. Состояние их исполнителей и метрик показано ниже.'}
          </FormHelperText>
        </Box>
        {error && (
          <Alert severity="error" sx={{ mb: 2 }}>
            {error}{' '}
            <Button size="small" onClick={checkList} disabled={listLoading}>
              Обновить список задач
            </Button>
          </Alert>
        )}
        <Button type="submit" variant="contained" disabled={pending || !ready}>
          {pending ? 'Отправка задачи…' : 'Создать задачу'}
        </Button>
        {pending && (
          <Typography role="status" variant="body2" sx={{ mt: 1 }}>
            Ожидаем ответ сервера…
          </Typography>
        )}
      </Box>
    </Paper>
  );
}
export function TasksPage({ shared }: { shared: TasksShared }) {
  const jobs = useLiveQuery('jobs', getJobs, shared.auto);
  const nodes = useLiveQuery('task-nodes', getNodes, shared.auto);
  const workers = useLiveQuery('workers', getWorkers, shared.auto);
  const modules = useLiveQuery('modules', getModules, shared.auto);
  const navigate = useNavigate();
  useTaskReport(shared, 'tasks', [jobs, nodes, workers, modules], () => {
    jobs.refresh();
    nodes.refresh();
    workers.refresh();
    modules.refresh();
  });
  return (
    <>
      <Typography variant="h3" component="h1" sx={{ mb: 2 }}>
        Задачи
      </Typography>
      <CreateTask
        nodes={nodes}
        modules={modules}
        created={(job) => navigate(`/jobs/${job.jobId}`)}
        listLoading={jobs.loading}
        checkList={() => {
          jobs.refresh();
          document.getElementById('recent')?.scrollIntoView();
          document.getElementById('recent')?.focus();
        }}
      />
      <Paper
        component="section"
        variant="outlined"
        sx={{ p: { xs: 2, md: 3 }, mb: 3 }}
        aria-labelledby="availability-title"
      >
        <Typography variant="h5" component="h2" id="availability-title">
          Узлы и исполнители
        </Typography>
        <NodeAvailability nodes={nodes} workers={workers} />
      </Paper>
      <Typography variant="h5" component="h2" id="recent" tabIndex={-1} sx={{ mb: 1 }}>
        Последние задачи
      </Typography>
      <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
        До 20 задач, новые первыми. Прогресс — доля успешных частей, без оценки оставшегося времени.
      </Typography>
      <QueryNotice query={jobs} name="Задачи" />
      {jobs.data?.items.length === 0 && (
        <Alert severity="info">Задач пока нет. Создайте первую задачу выше.</Alert>
      )}
      <Stack spacing={2}>
        {jobs.data?.items.map((job) => (
          <Paper key={job.jobId} component="article" variant="outlined" sx={{ p: 2 }}>
            <Stack
              direction="row"
              sx={{ justifyContent: 'space-between', gap: 1, flexWrap: 'wrap' }}
            >
              <Link component={RouterLink} to={`/jobs/${job.jobId}`} variant="h6">
                Задача {job.jobId.slice(0, 8)}
              </Link>
              <Status status={job.status} />
            </Stack>
            <Typography variant="body2">
              N = {job.steps.toLocaleString('ru-RU')} · K = {job.parts} · Лимит исполнителей:{' '}
              {job.maxWorkers} · Узлов: {job.nodeIds.length}
            </Typography>
            <Progress job={job} />
            <Times job={job} />
            {job.result !== null && <Typography>Итог интегрирования: {job.result}</Typography>}
            {job.error && (
              <Alert severity="error" sx={{ mt: 1 }}>
                {job.error.message} ({job.error.code})
              </Alert>
            )}
          </Paper>
        ))}
      </Stack>
    </>
  );
}
export function TaskPage({ shared }: { shared: TasksShared }) {
  const { jobId = '' } = useParams();
  const job = useLiveQuery(`job:${jobId}`, (signal) => getJob(jobId, signal), shared.auto);
  const nodes = useLiveQuery('detail-nodes', getNodes, shared.auto);
  const workers = useLiveQuery('detail-workers', getWorkers, shared.auto);
  useTaskReport(shared, jobId, [job, nodes, workers], () => {
    job.refresh();
    nodes.refresh();
    workers.refresh();
  });
  const name = (id: string) =>
    nodes.data?.items.find((n) => n.nodeId === id)?.info.hostname ?? `Узел ${id.slice(0, 8)}`;
  const data = job.data;
  return (
    <>
      <Link component={RouterLink} to="/jobs">
        ← Все задачи
      </Link>
      <Typography variant="h3" component="h1" sx={{ my: 2 }}>
        Задача {jobId.slice(0, 8)}
      </Typography>
      <QueryNotice query={job} name="Задача" />
      {data && (
        <>
          <Paper variant="outlined" sx={{ p: { xs: 2, md: 3 }, mb: 3 }}>
            <Status status={data.status} />
            <Typography sx={{ mt: 2 }}>
              Интеграл 4/(1+x²) на [0, 1] · {data.moduleId} v{data.moduleVersion}
            </Typography>
            <Typography>
              N = {data.steps.toLocaleString('ru-RU')} · K = {data.parts} · Лимит исполнителей:{' '}
              {data.maxWorkers}
            </Typography>
            <Typography>Выбранные узлы: {data.nodeIds.map(name).join(', ')}</Typography>
            <Progress job={data} />
            <Times job={data} />
            {data.status === 'QUEUED' && (
              <Alert severity="info" sx={{ mt: 2 }}>
                Задача в очереди. Сервер ещё не выдал её первую часть. Причина ожидания в ответе
                задачи не указана.
              </Alert>
            )}
            {data.status === 'RUNNING' && (
              <Typography sx={{ mt: 1 }}>
                Сервер выдал части исполнителям; ожидаем принятые результаты.
              </Typography>
            )}
            {data.result !== null && (
              <Alert severity="success" sx={{ mt: 2 }}>
                <Typography component="p" sx={{ fontWeight: 600 }}>
                  Итог интегрирования: {data.result}
                </Typography>
                Сервер завершил сборку результата. Ориентир π ≈ {Math.PI}.
              </Alert>
            )}
            {data.error && (
              <Alert severity="error" sx={{ mt: 2 }}>
                Ошибка задачи: {data.error.message} ({data.error.code})
              </Alert>
            )}
          </Paper>
          <Typography variant="h5" component="h2" sx={{ mb: 1 }}>
            Части задачи
          </Typography>
          <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
            Диапазоны индексов [начало, конец): правая граница не включена. Длительность расчёта
            сообщает исполнитель; времена выдачи и приёма — сервер.
          </Typography>
          <TableContainer component={Paper} variant="outlined" sx={{ mb: 3 }}>
            <Table size="small" aria-label="Части задачи">
              <TableHead>
                <TableRow>
                  {[
                    'Часть',
                    'Диапазон',
                    'Узел',
                    'Состояние',
                    'Выдана / принята',
                    'Расчёт',
                    'Ошибка',
                  ].map((label) => (
                    <TableCell key={label}>{label}</TableCell>
                  ))}
                </TableRow>
              </TableHead>
              <TableBody>
                {data.subtasks.map((part) => (
                  <TableRow key={part.subtaskId}>
                    <TableCell>{part.partIndex + 1}</TableCell>
                    <TableCell sx={{ whiteSpace: 'nowrap' }}>
                      [{part.startInclusive}, {part.endExclusive})
                    </TableCell>
                    <TableCell>
                      {part.assignment ? (
                        <Link component={RouterLink} to={`/nodes/${part.assignment.nodeId}`}>
                          {name(part.assignment.nodeId)}
                        </Link>
                      ) : (
                        'Не назначен'
                      )}
                    </TableCell>
                    <TableCell>
                      <Status status={part.status} />
                    </TableCell>
                    <TableCell sx={{ minWidth: 170 }}>
                      {dateTime(part.assignment?.assignedAt ?? null)}
                      <br />
                      {dateTime(part.assignment?.receivedAt ?? null)}
                    </TableCell>
                    <TableCell sx={{ whiteSpace: 'nowrap' }}>
                      {part.assignment?.elapsedMs != null ? `${part.assignment.elapsedMs} мс` : '—'}
                    </TableCell>
                    <TableCell>
                      {part.assignment?.error
                        ? `${part.assignment.error.message} (${part.assignment.error.code})`
                        : '—'}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </TableContainer>
          <Typography
            variant="body2"
            color="text.secondary"
            sx={{ overflowWrap: 'anywhere', mb: 2 }}
          >
            Идентификатор задачи: {data.jobId}
          </Typography>
        </>
      )}
      <Paper variant="outlined" sx={{ p: 2 }}>
        <Typography variant="h5" component="h2">
          Текущее состояние узлов
        </Typography>
        <NodeAvailability nodes={nodes} workers={workers} />
      </Paper>
    </>
  );
}
