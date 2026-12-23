import { useCallback, useEffect, useRef, useState } from 'react';
import type { Dispatch, SetStateAction } from 'react';
import { Link as RouterLink, Route, Routes, useParams } from 'react-router-dom';
import {
  Accordion,
  AccordionDetails,
  AccordionSummary,
  Alert,
  AppBar,
  Box,
  Button,
  Checkbox,
  Chip,
  Collapse,
  Container,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  Divider,
  FormControlLabel,
  IconButton,
  Link,
  Menu,
  MenuItem,
  Paper,
  Stack,
  Switch,
  TextField,
  ToggleButton,
  ToggleButtonGroup,
  Toolbar,
  Tooltip,
  Typography,
} from '@mui/material';
import { TasksPage, TaskPage } from './Tasks.tsx';
import type { QueryState } from './polling.ts';
import { querySummary } from './polling.ts';
import type { NodeState } from './model.ts';
import { ApiError, getNode, getNodes, loadResources } from './api.ts';
import { bytes, dateTime, elapsedText, exactTime, percent, serverNow } from './format.ts';
import { useLiveQuery } from './useLiveQuery.ts';
import { HistoryChart } from './HistoryChart.tsx';
import { Averages, CsvExport, LimitFields, useMonotonicTick } from './AnalysisPanels.tsx';
import { matchLabels, matchNode, parseLimits } from './analysis.ts';
import type { LimitInputs, Match } from './analysis.ts';
import {
  defaultSettings,
  effectiveNode,
  readSettings,
  searchNodes,
  settingsKey,
  sortNodes,
  stableOrder,
  warnings,
} from './presentation.ts';
import type { SortMode, WarningSettings } from './presentation.ts';
import { ComputerStatus, Disks, Problems, ResourceSummary, Stamp } from './ComputerResources.tsx';

type PageStatus = ReturnType<typeof querySummary>;
interface Shared {
  auto: boolean;
  settings: WarningSettings;
  report: (status: PageStatus) => void;
  refreshRef: React.RefObject<() => void>;
  setDiskRule: (id: string, mount: string, enabled: boolean) => void;
}
function useReport(
  shared: Shared,
  key: string,
  queries: QueryState<unknown>[],
  refresh: () => void,
) {
  shared.refreshRef.current = refresh;
  const status = querySummary(queries);
  useEffect(() => {
    shared.report(status);
  }, [shared.report, key, status.loading, status.error, status.confirmedMonotonic]);
}
function LoadingCards() {
  return (
    <Box
      role="status"
      aria-label="Загрузка компьютеров"
      sx={{ height: 190, borderRadius: 3, bgcolor: 'action.hover' }}
    />
  );
}
function ConnectionProblem<T>({ query }: { query: QueryState<T> }) {
  if (!query.error) return null;
  return (
    <Alert severity="error" sx={{ mb: 2 }}>
      Нет подтверждения связи с сервером.{' '}
      {query.data ? 'Показаны прежние данные.' : 'Не удалось получить данные.'} Попробуйте обновить.
    </Alert>
  );
}
function Empty({ title, children }: { title: string; children?: React.ReactNode }) {
  return (
    <Box sx={{ py: 6, textAlign: 'center' }}>
      <Typography variant="h6" component="h2">
        {title}
      </Typography>
      <Typography variant="body2" color="text.secondary" sx={{ mt: 1 }}>
        {children}
      </Typography>
    </Box>
  );
}
const emptyFilters: LimitInputs = { cpu: '', ram: '', disk: '' };
function ComputerCard({
  node,
  match,
  now,
  messages,
  unconfirmed,
}: {
  node: NodeState;
  match: Match;
  now: number;
  messages: string[];
  unconfirmed: boolean;
}) {
  return (
    <Paper
      variant="outlined"
      component="article"
      sx={{ p: { xs: 2.5, md: 3 }, borderColor: 'divider' }}
    >
      <Stack
        direction={{ xs: 'column', sm: 'row' }}
        sx={{ justifyContent: 'space-between', gap: { xs: 1, sm: 2 }, alignItems: 'flex-start' }}
      >
        <Box sx={{ minWidth: 0 }}>
          <Link
            component={RouterLink}
            to={`/nodes/${node.nodeId}`}
            variant="h6"
            underline="hover"
            sx={{ fontSize: '1.2rem', overflowWrap: 'anywhere' }}
          >
            {node.info.hostname}
          </Link>
          <Typography variant="body2" color="text.secondary">
            {node.info.os === 'linux' ? 'Linux' : 'Windows'}
          </Typography>
        </Box>
        <Box sx={{ textAlign: { xs: 'left', sm: 'right' }, maxWidth: { xs: '100%', sm: '60%' } }}>
          <ComputerStatus node={node} now={now} unconfirmed={unconfirmed} />
        </Box>
      </Stack>
      <ResourceSummary node={node} />
      <Problems messages={messages} />
      {match.status !== 'idle' && (
        <Box sx={{ borderTop: '1px solid', borderColor: 'divider', mt: 2, pt: 1.5 }}>
          <Stack direction="row" sx={{ alignItems: 'center', gap: 1, flexWrap: 'wrap' }}>
            <Chip
              size="small"
              label={matchLabels[match.status]}
              color={match.status === 'fits' ? 'success' : 'default'}
              variant="outlined"
            />
            {match.volumes.length > 0 && (
              <Typography
                variant="caption"
                color="text.secondary"
                sx={{ overflowWrap: 'anywhere' }}
              >
                Подходящие диски: {match.volumes.join(', ')}
              </Typography>
            )}
          </Stack>
          {match.reasons.map((reason) => (
            <Typography variant="body2" color="text.secondary" key={reason} sx={{ mt: 0.5 }}>
              {reason}
            </Typography>
          ))}
        </Box>
      )}
    </Paper>
  );
}
function Overview({ shared }: { shared: Shared }) {
  const query = useLiveQuery('nodes', getNodes, shared.auto);
  useReport(shared, 'overview', [query], query.refresh);
  const tick = useMonotonicTick(),
    data = query.data;
  const now = data ? serverNow(data.evaluatedAt, query.confirmedMonotonic ?? tick, tick) : 0;
  const [inputs, setInputs] = useState<LimitInputs>(emptyFilters),
    [draft, setDraft] = useState<LimitInputs>(emptyFilters);
  const filterButton = useRef<HTMLButtonElement>(null);
  const [expanded, setExpanded] = useState(false),
    [view, setView] = useState('all'),
    [search, setSearch] = useState('');
  const [sort, setSort] = useState<SortMode>('name'),
    [revision, setRevision] = useState(0);
  const order = useRef<{ key: string; ids: string[] }>({ key: '', ids: [] });
  const parsed = parseLimits(inputs),
    draftParsed = parseLimits(draft),
    threshold = parseLimits(shared.settings.thresholds);
  const active = Object.values(parsed.limits).some((v) => v !== null);
  const nodes = (data?.items ?? []).map((n) => effectiveNode(n, now, data!.staleAfterSeconds));
  const key = `${sort}:${revision}`;
  order.current = {
    key,
    ids: stableOrder(
      order.current.ids,
      sortNodes(nodes, sort, query.error != null),
      key !== order.current.key,
    ),
  };
  const visible = searchNodes(nodes, search).map((node) => ({
    node,
    match: matchNode(node, parsed.limits, now, data!.staleAfterSeconds, query.error != null),
  }));
  const rank = new Map(order.current.ids.map((id, i) => [id, i]));
  const shown = visible
    .filter((e) => !active || view === 'all' || e.match.status === view)
    .sort((a, b) => rank.get(a.node.nodeId)! - rank.get(b.node.nodeId)!);
  function clear() {
    filterButton.current?.focus();
    setInputs(emptyFilters);
    setDraft(emptyFilters);
    setView('all');
  }
  function remove(field: keyof LimitInputs) {
    filterButton.current?.focus();
    const next = { ...inputs, [field]: '' };
    setInputs(next);
    setDraft(next);
    if (Object.values(next).every((v) => !v)) setView('all');
  }
  return (
    <>
      <Typography variant="h3" component="h1" sx={{ mb: 2 }}>
        Компьютеры
      </Typography>
      <Stack direction="row" sx={{ flexWrap: 'wrap', columnGap: 3, rowGap: 1, mb: 3 }}>
        <Typography variant="body2">
          <strong>{nodes.length}</strong> всего
        </Typography>
        <Typography variant="body2" color={query.error ? 'text.secondary' : 'success.dark'}>
          <strong>{query.error ? '—' : nodes.filter((n) => n.freshness === 'fresh').length}</strong>{' '}
          со свежими данными
        </Typography>
        <Typography variant="body2" color="text.secondary">
          <strong>{nodes.filter((n) => n.freshness !== 'fresh').length}</strong> без свежих данных
          {nodes.some((n) => n.freshness === 'no_data')
            ? ` · ${nodes.filter((n) => n.freshness === 'no_data').length} ещё без измерений`
            : ''}
        </Typography>
      </Stack>
      <ConnectionProblem query={query} />
      <Stack
        direction={{ xs: 'column', sm: 'row' }}
        sx={{ gap: 1.5, mb: 2, alignItems: { sm: 'center' } }}
      >
        <TextField
          size="small"
          placeholder="Поиск по имени"
          aria-label="Поиск по имени"
          value={search}
          onChange={(event) => setSearch(event.target.value)}
          slotProps={{ htmlInput: { 'aria-label': 'Поиск по имени' } }}
          sx={{ flex: 1 }}
        />
        <Button
          ref={filterButton}
          variant={active ? 'contained' : 'outlined'}
          onClick={() => {
            setExpanded(!expanded);
            setDraft(inputs);
          }}
          aria-expanded={expanded}
          aria-controls="computer-filters"
        >
          Фильтры
          {active ? ` · ${Object.values(parsed.limits).filter((v) => v !== null).length}` : ''}
        </Button>
        <TextField
          select
          size="small"
          value={sort}
          onChange={(event) => setSort(event.target.value as SortMode)}
          slotProps={{ select: { native: true }, htmlInput: { 'aria-label': 'Сортировка' } }}
          sx={{ minWidth: 190 }}
        >
          <option value="name">По имени</option>
          <option value="cpu">CPU: выше сначала</option>
          <option value="memory">Память: больше сначала</option>
          <option value="updated">Последние обновления</option>
        </TextField>
        {sort !== 'name' && (
          <Tooltip title="Порядок сохраняется при автообновлении">
            <Button size="small" onClick={() => setRevision((v) => v + 1)}>
              Обновить порядок
            </Button>
          </Tooltip>
        )}
      </Stack>
      <Collapse in={expanded}>
        <Paper variant="outlined" id="computer-filters" sx={{ p: 2.5, mb: 2 }}>
          <LimitFields value={draft} onChange={setDraft} />
          <Typography variant="caption" color="text.secondary">
            По текущим свежим данным. Место проверяется на одном диске; служебные разделы тоже
            участвуют. Пустое поле снимает условие.
          </Typography>
          <Stack direction="row" spacing={1} sx={{ mt: 2 }}>
            <Button
              variant="contained"
              disabled={!draftParsed.valid}
              onClick={() => {
                setInputs(draft);
                setView('all');
                setExpanded(false);
                filterButton.current?.focus();
              }}
            >
              Применить
            </Button>
            <Button
              onClick={() => {
                clear();
                setExpanded(false);
              }}
            >
              Сбросить
            </Button>
          </Stack>
        </Paper>
      </Collapse>
      {active && (
        <>
          <Stack direction="row" sx={{ gap: 1, flexWrap: 'wrap', mb: 1.5 }}>
            {inputs.cpu && (
              <Chip
                size="small"
                label={`CPU ≤ ${percent(parsed.limits.cpuMax)}`}
                onDelete={() => remove('cpu')}
              />
            )}
            {inputs.ram && (
              <Chip
                size="small"
                label={`Память ≥ ${new Intl.NumberFormat('ru-RU', { maximumSignificantDigits: 15 }).format(parsed.limits.ramMinBytes! / 1e9)} GB`}
                onDelete={() => remove('ram')}
              />
            )}
            {inputs.disk && (
              <Chip
                size="small"
                label={`Диск ≥ ${new Intl.NumberFormat('ru-RU', { maximumSignificantDigits: 15 }).format(parsed.limits.diskMinBytes! / 1e9)} GB`}
                onDelete={() => remove('disk')}
              />
            )}
            <Button size="small" onClick={clear}>
              Сбросить
            </Button>
          </Stack>
          <ToggleButtonGroup
            exclusive
            size="small"
            value={view}
            aria-label="Результат отбора"
            onChange={(_, value: string | null) => {
              if (value) setView(value);
            }}
            sx={{ mb: 2, flexWrap: 'wrap' }}
          >
            <ToggleButton value="all">Все</ToggleButton>
            {(['fits', 'fails', 'unknown'] as const).map((status) => (
              <ToggleButton key={status} value={status}>
                {matchLabels[status]} · {visible.filter((e) => e.match.status === status).length}
              </ToggleButton>
            ))}
          </ToggleButtonGroup>
        </>
      )}
      {!data && query.loading && <LoadingCards />}
      {data &&
        (!nodes.length ? (
          <Empty title="Компьютеры ещё не подключены">
            Запустите сборщик метрик и укажите адрес сервера.
          </Empty>
        ) : !shown.length ? (
          <Empty title="Компьютеры не найдены">
            Измените поиск или условия отбора.{' '}
            <Button
              size="small"
              onClick={() => {
                setSearch('');
                clear();
              }}
            >
              Показать все
            </Button>
          </Empty>
        ) : (
          <Stack spacing={2}>
            {shown.map(({ node, match }) => (
              <ComputerCard
                unconfirmed={query.error != null}
                key={node.nodeId}
                node={node}
                match={match}
                now={now}
                messages={
                  threshold.valid
                    ? warnings(
                        node,
                        threshold.limits,
                        shared.settings,
                        now,
                        data.staleAfterSeconds,
                        query.error != null,
                      )
                    : []
                }
              />
            ))}
          </Stack>
        ))}
    </>
  );
}
function AboutComputer({ node }: { node: NodeState }) {
  const [copied, setCopied] = useState<string>();
  async function copy() {
    try {
      if (navigator.clipboard && window.isSecureContext)
        await navigator.clipboard.writeText(node.nodeId);
      else {
        const input = document.createElement('textarea');
        input.value = node.nodeId;
        document.body.append(input);
        input.select();
        const ok = document.execCommand('copy');
        input.remove();
        if (!ok) throw new Error();
      }
      setCopied('Идентификатор скопирован');
    } catch {
      setCopied('Выделите и скопируйте идентификатор вручную');
    }
  }
  return (
    <Accordion
      disableGutters
      elevation={0}
      sx={{ mt: 3, bgcolor: 'transparent', '&:before': { display: 'none' } }}
    >
      <AccordionSummary expandIcon={<span>⌄</span>} sx={{ px: 0 }}>
        <Typography variant="h6" component="h2">
          О компьютере
        </Typography>
      </AccordionSummary>
      <AccordionDetails sx={{ px: 0 }}>
        <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 2 }}>
          {[
            ['Операционная система', node.info.osVersion],
            ['Логических CPU', node.info.logicalCpuCount],
            ['Архитектура', node.info.architecture],
            ['Сборщик метрик', node.info.collectorVersion],
            ['Адрес', node.lastSourceAddress],
            ['Регистрация', dateTime(node.registeredAt)],
          ].map(([label, value]) => (
            <Box key={String(label)}>
              <Typography variant="caption" color="text.secondary">
                {label}
              </Typography>
              <Typography>{value ?? '—'}</Typography>
            </Box>
          ))}
        </Box>
        <Typography variant="body2" sx={{ overflowWrap: 'anywhere', mt: 2 }}>
          Идентификатор: {node.nodeId}
        </Typography>
        <Button
          size="small"
          onClick={() => {
            void copy();
          }}
        >
          Копировать идентификатор
        </Button>
        <Typography variant="caption" role="status">
          {copied}
        </Typography>
        <Typography variant="caption" component="p" color="text.secondary">
          Последнее получение: {exactTime(node.lastReceivedAt)}. Измерено:{' '}
          {exactTime(node.latest?.measurement.measuredAt)}.
        </Typography>
      </AccordionDetails>
    </Accordion>
  );
}
function NodePage({ shared }: { shared: Shared }) {
  const { nodeId = '' } = useParams();
  const [period, setPeriod] = useState(15);
  const query = useLiveQuery(`node:${nodeId}`, (signal) => getNode(nodeId, signal), shared.auto);
  const missing = query.error instanceof ApiError && query.error.status === 404;
  const resources = useLiveQuery(
    query.data && !missing ? `resources:${nodeId}:${period}` : null,
    (signal) =>
      loadResources(
        nodeId,
        period,
        signal,
        serverNow(
          query.data!.evaluatedAt,
          query.confirmedMonotonic ?? performance.now(),
          performance.now(),
        ),
      ),
    shared.auto,
  );
  useReport(shared, `node:${nodeId}:${period}`, [query, resources], () => {
    query.refresh();
    resources.refresh();
  });
  const tick = useMonotonicTick(),
    data = query.data;
  const now = data ? serverNow(data.evaluatedAt, query.confirmedMonotonic ?? tick, tick) : 0;
  const node = data ? effectiveNode(data.node, now, data.staleAfterSeconds) : undefined;
  const threshold = parseLimits(shared.settings.thresholds),
    bundle = resources.data;
  return (
    <>
      <Link component={RouterLink} to="/" underline="hover" variant="body2">
        ← Компьютеры
      </Link>
      {missing ? (
        <Empty title="Компьютер не найден">Проверьте ссылку или вернитесь к списку.</Empty>
      ) : (
        <>
          <Stack
            direction={{ xs: 'column', sm: 'row' }}
            sx={{
              mt: 1.5,
              mb: 2.5,
              alignItems: { sm: 'center' },
              justifyContent: 'space-between',
              gap: 1,
            }}
          >
            <Box sx={{ minWidth: 0 }}>
              <Typography variant="h3" component="h1" sx={{ overflowWrap: 'anywhere' }}>
                {node?.info.hostname ?? 'Компьютер'}
              </Typography>
              <Typography variant="body2" color="text.secondary">
                {node ? (node.info.os === 'linux' ? 'Linux' : 'Windows') : ''}
              </Typography>
            </Box>
            {node && <ComputerStatus node={node} now={now} unconfirmed={query.error != null} />}
          </Stack>
          <ConnectionProblem query={query} />
          {!node && query.loading && <LoadingCards />}
          {node && data && (
            <>
              <Paper variant="outlined" sx={{ p: { xs: 2.5, md: 3 }, mb: 3 }}>
                <ResourceSummary node={node} flush />
                <Problems
                  messages={
                    threshold.valid
                      ? warnings(
                          node,
                          threshold.limits,
                          shared.settings,
                          now,
                          data.staleAfterSeconds,
                          query.error != null,
                        )
                      : []
                  }
                />
              </Paper>
              <Box component="section" aria-labelledby="history-title" sx={{ mb: 4 }}>
                <Stack
                  direction={{ xs: 'column', md: 'row' }}
                  sx={{ justifyContent: 'space-between', gap: 1.5, mb: 2 }}
                >
                  <Typography variant="h5" component="h2" id="history-title">
                    История
                  </Typography>
                  <Stack
                    direction="row"
                    sx={{ gap: 1.5, flexWrap: 'wrap', alignItems: 'flex-start' }}
                  >
                    <ToggleButtonGroup
                      exclusive
                      size="small"
                      value={period}
                      aria-label="Период истории"
                      onChange={(_, value: number | null) => {
                        if (value !== null) setPeriod(value);
                      }}
                    >
                      <ToggleButton value={15}>15 минут</ToggleButton>
                      <ToggleButton value={60}>1 час</ToggleButton>
                      <ToggleButton value={1440}>24 часа</ToggleButton>
                    </ToggleButtonGroup>
                    <CsvExport
                      key={`${nodeId}:${period}`}
                      nodeId={nodeId}
                      from={bundle?.history.from}
                      to={bundle?.history.to}
                      disabled={resources.error != null || query.error != null}
                    />
                  </Stack>
                </Stack>
                {bundle?.history.truncated && (
                  <Alert severity="warning" sx={{ mb: 2 }}>
                    Графики ограничены первыми {bundle.history.items.length} измерениями. Средние и
                    CSV используют полную выборку.
                  </Alert>
                )}
                {resources.error != null && !bundle && (
                  <Alert severity="error">История недоступна. Повторите обновление.</Alert>
                )}
                <Box
                  sx={{
                    display: 'grid',
                    gridTemplateColumns: { xs: '1fr', lg: '1fr 1fr' },
                    gap: 2,
                    minHeight: { xs: 680, lg: 332 },
                  }}
                >
                  {bundle ? (
                    <>
                      <HistoryChart
                        key={`${nodeId}:${period}:cpu`}
                        data={bundle.history}
                        metric="cpu"
                        staleSeconds={data.staleAfterSeconds}
                      />
                      <HistoryChart
                        key={`${nodeId}:${period}:ram`}
                        data={bundle.history}
                        metric="ram"
                        staleSeconds={data.staleAfterSeconds}
                      />
                    </>
                  ) : (
                    <>
                      <Box
                        aria-label="Загрузка графика CPU"
                        sx={{ height: 332, borderRadius: 3, bgcolor: 'action.hover' }}
                      />
                      <Box
                        aria-label="Загрузка графика памяти"
                        sx={{ height: 332, borderRadius: 3, bgcolor: 'action.hover' }}
                      />
                    </>
                  )}
                </Box>
                <Averages
                  period={period}
                  data={bundle?.analysis}
                  updating={resources.loading}
                  error={resources.error}
                />
              </Box>
              <Box
                component="section"
                sx={{ pt: 3, borderTop: '1px solid', borderColor: 'divider' }}
              >
                <Typography variant="h5" component="h2" sx={{ mb: 1 }}>
                  Диски
                </Typography>
                <Disks node={node} settings={shared.settings} setDiskRule={shared.setDiskRule} />
              </Box>
              <AboutComputer key={nodeId} node={node} />
            </>
          )}
        </>
      )}
    </>
  );
}
function WarningDialog({
  open,
  close,
  settings,
  setSettings,
  storageError,
  returnFocus,
}: {
  open: boolean;
  close: () => void;
  settings: WarningSettings;
  setSettings: Dispatch<SetStateAction<WarningSettings>>;
  storageError: boolean;
  returnFocus: () => void;
}) {
  const [draft, setDraft] = useState(settings.thresholds);
  useEffect(() => {
    if (open) setDraft(settings.thresholds);
  }, [open, settings.thresholds]);
  return (
    <Dialog
      slotProps={{ transition: { onExited: returnFocus } }}
      open={open}
      onClose={close}
      fullWidth
      maxWidth="md"
      aria-labelledby="warning-title"
    >
      <DialogTitle id="warning-title">Настроить предупреждения</DialogTitle>
      <DialogContent>
        <Typography variant="body2" sx={{ mb: 2 }}>
          Общие для всех компьютеров. Эти настройки не меняют фильтры списка.
        </Typography>
        <LimitFields value={draft} onChange={setDraft} threshold />
        <Typography variant="body2" color="text.secondary" sx={{ mt: 1 }}>
          Чтобы отключить условие, очистите его поле. Это настройки для вашего браузера, без
          синхронизации с другими устройствами.
        </Typography>
        <Typography variant="body2" color="text.secondary" sx={{ mt: 2 }}>
          Исключения для места на конкретном диске настраиваются в его подробностях. EFI-разделы
          Linux изначально исключены; маленький размер сам по себе не означает служебный раздел.
        </Typography>
        <Accordion disableGutters elevation={0} sx={{ '&:before': { display: 'none' } }}>
          <AccordionSummary expandIcon={<span>⌄</span>} sx={{ px: 0 }}>
            <Typography variant="body2" color="primary">
              Как работают предупреждения
            </Typography>
          </AccordionSummary>
          <AccordionDetails sx={{ px: 0 }}>
            <Typography variant="body2">
              CPU — строго выше максимума. Память и каждый включённый диск — строго ниже минимума.
              Равенство допустимо. Недоступные и старые значения не вызывают свежих тревог;
              отсутствие предупреждения не подтверждает наличие данных.
            </Typography>
          </AccordionDetails>
        </Accordion>
        {storageError && (
          <Alert severity="warning">
            Браузер не разрешил сохранение. Настройки действуют до закрытия страницы.
          </Alert>
        )}
      </DialogContent>
      <DialogActions>
        <Button onClick={close}>Отмена</Button>
        <Button
          variant="contained"
          disabled={!parseLimits(draft).valid}
          onClick={() => {
            setSettings((s) => ({ ...s, thresholds: draft }));
            close();
          }}
        >
          Сохранить
        </Button>
      </DialogActions>
    </Dialog>
  );
}
export function App() {
  const [auto, setAuto] = useState(true),
    [menu, setMenu] = useState<HTMLElement | null>(null),
    [warningOpen, setWarningOpen] = useState(false);
  const [settings, setSettings] = useState<WarningSettings>(() => {
    try {
      return readSettings(localStorage.getItem(settingsKey));
    } catch {
      return defaultSettings;
    }
  });
  const [storageError, setStorageError] = useState(false);
  useEffect(() => {
    try {
      localStorage.setItem(settingsKey, JSON.stringify(settings));
      setStorageError(false);
    } catch {
      setStorageError(true);
    }
  }, [settings]);
  const [status, report] = useState<PageStatus>({
    loading: true,
    error: false,
    confirmedMonotonic: undefined,
  });
  const menuButton = useRef<HTMLButtonElement>(null);
  const refreshRef = useRef<() => void>(() => {}),
    tick = useMonotonicTick();
  const setDiskRule = useCallback(
    (id: string, mount: string, enabled: boolean) =>
      setSettings((s) => ({
        ...s,
        disks: { ...s.disks, [id]: { ...s.disks[id], [mount]: enabled } },
      })),
    [],
  );
  const shared: Shared = { auto, settings, report, refreshRef, setDiskRule };
  const updated = status.error
    ? 'Не все данные обновлены'
    : status.confirmedMonotonic === undefined
      ? 'Получаем данные…'
      : `${auto ? 'Обновлено' : 'Пауза · обновлено'} ${elapsedText(tick - status.confirmedMonotonic)}`;
  return (
    <>
      <Box
        component="a"
        href="#main-content"
        onClick={(event) => {
          event.preventDefault();
          const main = document.getElementById('main-content');
          main?.focus();
          main?.scrollIntoView();
        }}
        sx={{
          position: 'absolute',
          top: -100,
          left: 16,
          zIndex: 1500,
          p: 1,
          bgcolor: 'white',
          '&:focus': { top: 8 },
        }}
      >
        К содержимому
      </Box>
      <AppBar
        position="static"
        elevation={0}
        color="inherit"
        sx={{ borderBottom: '1px solid', borderColor: 'divider' }}
      >
        <Container maxWidth="lg">
          <Toolbar disableGutters sx={{ minHeight: 64, gap: { xs: 1, sm: 2 } }}>
            <Link component={RouterLink} to="/" color="text.primary" underline="none" variant="h6">
              LANSolver
            </Link>
            <Link
              component={RouterLink}
              to="/"
              underline="hover"
              variant="body2"
              sx={{ display: { xs: 'none', sm: 'inline' } }}
            >
              Компьютеры
            </Link>
            <Link component={RouterLink} to="/jobs" underline="hover" variant="body2">
              Задачи
            </Link>
            <Typography
              variant="caption"
              title="Состояние всех запросов текущей страницы"
              color={status.error ? 'error.main' : 'text.secondary'}
              sx={{ ml: 'auto', maxWidth: { xs: 135, sm: 230 }, lineHeight: 1.3 }}
              role="status"
            >
              {updated}
            </Typography>
            <Tooltip title={status.loading ? 'Обновление данных' : 'Обновить данные'}>
              <span>
                <IconButton
                  aria-label="Обновить данные"
                  size="small"
                  onClick={() => refreshRef.current()}
                  disabled={status.loading}
                  sx={{ width: 34, height: 34 }}
                >
                  <Box component="span" sx={{ fontSize: 24 }}>
                    ↻
                  </Box>
                </IconButton>
              </span>
            </Tooltip>
            <IconButton
              ref={menuButton}
              size="small"
              aria-label="Настройки и обновление"
              aria-haspopup="menu"
              aria-expanded={!!menu}
              onClick={(event) => setMenu(event.currentTarget)}
            >
              <span aria-hidden="true">⋮</span>
            </IconButton>
            <Menu anchorEl={menu} open={!!menu} onClose={() => setMenu(null)}>
              <MenuItem
                onClick={() => {
                  setWarningOpen(true);
                  setMenu(null);
                }}
              >
                Настроить предупреждения
              </MenuItem>
              <Divider />
              <MenuItem disableRipple>
                <FormControlLabel
                  control={
                    <Switch size="small" checked={auto} onChange={(_, value) => setAuto(value)} />
                  }
                  label="Автообновление"
                />
              </MenuItem>
              <Typography
                variant="caption"
                color="text.secondary"
                component="li"
                sx={{ px: 2, pb: 1 }}
              >
                Каждые 10 секунд после ответа
              </Typography>
            </Menu>
          </Toolbar>
        </Container>
      </AppBar>
      <Container
        component="main"
        id="main-content"
        tabIndex={-1}
        maxWidth="lg"
        sx={{ py: { xs: 3, md: 4 }, pb: 6 }}
      >
        <Routes>
          <Route path="/" element={<Overview shared={shared} />} />
          <Route path="/jobs" element={<TasksPage shared={shared} />} />
          <Route path="/jobs/:jobId" element={<TaskPage shared={shared} />} />
          <Route path="/nodes/:nodeId" element={<NodePage shared={shared} />} />
          <Route
            path="*"
            element={
              <Empty title="Страница не найдена">
                <Link component={RouterLink} to="/">
                  Компьютеры
                </Link>
              </Empty>
            }
          />
        </Routes>
      </Container>
      <WarningDialog
        returnFocus={() => menuButton.current?.focus()}
        open={warningOpen}
        close={() => setWarningOpen(false)}
        settings={settings}
        setSettings={setSettings}
        storageError={storageError}
      />
    </>
  );
}
