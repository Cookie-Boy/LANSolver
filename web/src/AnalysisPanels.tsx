import { useEffect, useRef, useState } from 'react';
import {
  Accordion,
  AccordionDetails,
  AccordionSummary,
  Alert,
  Box,
  Button,
  LinearProgress,
  Stack,
  TextField,
  Tooltip,
  Typography,
} from '@mui/material';
import type { AnalysisResult } from './model.ts';
import { parseLimits } from './analysis.ts';
import type { LimitInputs } from './analysis.ts';
import { bytes, dateTime, exactTime, measurementCount, percent } from './format.ts';
import { downloadCsv } from './api.ts';

export function useMonotonicTick() {
  const [now, setNow] = useState(performance.now());
  useEffect(() => {
    const timer = setInterval(() => setNow(performance.now()), 1000);
    return () => clearInterval(timer);
  }, []);
  return now;
}
export function LimitFields({
  value,
  onChange,
  threshold = false,
}: {
  value: LimitInputs;
  onChange: (value: LimitInputs) => void;
  threshold?: boolean;
}) {
  const parsed = parseLimits(value);
  return (
    <Box
      sx={{
        display: 'grid',
        gridTemplateColumns: { xs: '1fr', md: 'repeat(3, 1fr)' },
        gap: 2,
        py: 1,
      }}
    >
      {(['cpu', 'ram', 'disk'] as const).map((key) => {
        const label = {
          cpu: 'Загрузка CPU не выше',
          ram: 'Доступная память от',
          disk: 'Место на одном диске от',
        }[key];
        const unit = key === 'cpu' ? '%' : 'GB';
        return (
          <Box key={key}>
            <Typography
              component="label"
              htmlFor={`${threshold ? 'warning' : 'filter'}-${key}`}
              variant="body2"
              sx={{ display: 'block', mb: 0.7 }}
            >
              {label}{' '}
              <Box component="span" color="text.secondary">
                · {unit}
              </Box>
            </Typography>
            <TextField
              fullWidth
              size="small"
              id={`${threshold ? 'warning' : 'filter'}-${key}`}
              value={value[key]}
              onChange={(event) => onChange({ ...value, [key]: event.target.value })}
              error={!!parsed.errors[key]}
              helperText={parsed.errors[key]}
              slotProps={{
                htmlInput: {
                  inputMode: 'decimal',
                  'aria-label': `${threshold ? 'Предупреждения' : 'Фильтр'}: ${label}, ${unit}`,
                },
              }}
            />
          </Box>
        );
      })}
    </Box>
  );
}
export const periodLabel = (minutes: number) =>
  minutes === 15 ? 'последние 15 минут' : minutes === 60 ? 'последний час' : 'последние 24 часа';
export function Averages({
  data,
  updating,
  error,
  period,
}: {
  data?: AnalysisResult;
  updating: boolean;
  error?: unknown;
  period: number;
}) {
  const incomplete =
    data && (data.gapCount > 0 || data.cpu.unknownCount > 0 || data.ramAvailable.unknownCount > 0);
  return (
    <Box sx={{ minHeight: 150, py: 2 }} aria-busy={updating}>
      <Stack direction="row" sx={{ alignItems: 'baseline', gap: 1, flexWrap: 'wrap' }}>
        <Typography variant="subtitle2" component="h3">
          Средние значения · {periodLabel(period)}
        </Typography>
        {updating && (
          <Typography variant="caption" color="text.secondary" role="status">
            Обновление…
          </Typography>
        )}
      </Stack>
      <Stack direction={{ xs: 'column', sm: 'row' }} spacing={{ xs: 0.5, sm: 3 }} sx={{ my: 1 }}>
        <Typography>
          CPU: <Box component="strong">{data ? percent(data.cpu.mean) : '—'}</Box>
        </Typography>
        <Typography>
          Доступная память:{' '}
          <Box component="strong">{data ? bytes(data.ramAvailable.mean) : '—'}</Box>
        </Typography>
      </Stack>
      {data ? (
        <Typography variant="body2" color="text.secondary">
          {data.totalMeasurements ? measurementCount(data.totalMeasurements) : 'Измерений ещё нет'}
          {data.firstReceivedAt &&
          Date.parse(data.firstReceivedAt) - Date.parse(data.from) > data.gapThresholdSeconds * 1000
            ? ` · данные поступают с ${dateTime(data.firstReceivedAt, true)}`
            : ''}
          {data.totalMeasurements === 1 ? ' · одно наблюдение' : ''}
        </Typography>
      ) : (
        <Typography variant="body2" color="text.secondary">
          {error ? 'Не удалось получить средние' : 'Загружаем данные…'}
        </Typography>
      )}
      <Box sx={{ minHeight: 20 }}>
        {(updating || error != null) && data && (
          <Typography variant="caption" color={error ? 'warning.main' : 'text.secondary'}>
            Показано прежнее окно: {dateTime(data.from, true)} — {dateTime(data.to, true)}
          </Typography>
        )}
      </Box>
      {error != null && (
        <Alert severity="warning" sx={{ mt: 1 }}>
          История и средние не обновлены.{' '}
          {data ? 'Показан предыдущий результат.' : 'Попробуйте обновить страницу.'}
        </Alert>
      )}
      {incomplete && (
        <Typography variant="body2" color="warning.main" sx={{ mt: 0.5 }}>
          Есть перерывы или недоступные показатели — подробнее в расчёте.
        </Typography>
      )}
      {data && (
        <Accordion
          disableGutters
          elevation={0}
          sx={{ bgcolor: 'transparent', '&:before': { display: 'none' } }}
        >
          <AccordionSummary expandIcon={<span>⌄</span>} sx={{ px: 0, minHeight: 36 }}>
            <Typography variant="body2" color="primary">
              Подробнее о расчёте
            </Typography>
          </AccordionSummary>
          <AccordionDetails sx={{ px: 0, pt: 0 }}>
            <Typography variant="body2">
              Среднее известных значений: каждое измерение имеет равный вес. Промежутки без данных
              не заполняются.
            </Typography>
            <Typography variant="body2" sx={{ mt: 1 }}>
              Период: {exactTime(data.from)} — {exactTime(data.to)}.
            </Typography>
            <Typography variant="body2">
              Наблюдения: {dateTime(data.firstReceivedAt)} — {dateTime(data.lastReceivedAt)}.
            </Typography>
            <Typography variant="body2">
              CPU: {data.cpu.knownCount} известных, {data.cpu.unknownCount} недоступных. Память:{' '}
              {data.ramAvailable.knownCount} известных, {data.ramAvailable.unknownCount}{' '}
              недоступных.
            </Typography>
            <Typography variant="body2">
              Перерывов дольше {data.gapThresholdSeconds} с: {data.gapCount}; наибольший —{' '}
              {data.maxGapSeconds.toLocaleString('ru-RU')} с.
            </Typography>
          </AccordionDetails>
        </Accordion>
      )}
    </Box>
  );
}
export function CsvExport({
  nodeId,
  from,
  to,
  disabled,
}: {
  nodeId: string;
  from?: string;
  to?: string;
  disabled: boolean;
}) {
  const active = useRef<AbortController | null>(null);
  const [state, setState] = useState<{
    busy: boolean;
    loaded: number;
    total: number | null;
    message?: string;
    error?: string;
    from?: string;
    to?: string;
  }>({ busy: false, loaded: 0, total: null });
  useEffect(
    () => () => {
      active.current?.abort();
    },
    [],
  );
  async function save() {
    if (!from || !to || active.current) return;
    const controller = new AbortController();
    active.current = controller;
    setState({ busy: true, loaded: 0, total: null, from, to });
    try {
      const file = await downloadCsv(nodeId, from, to, controller.signal, (loaded, total) => {
        if (!controller.signal.aborted) setState({ busy: true, loaded, total, from, to });
      });
      if (controller.signal.aborted) return;
      const url = URL.createObjectURL(file.blob),
        anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = file.filename;
      document.body.append(anchor);
      anchor.click();
      anchor.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      setState({
        busy: false,
        loaded: file.blob.size,
        total: file.blob.size,
        from,
        to,
        message: `CSV скачан · ${measurementCount(file.measurements)}`,
      });
    } catch (error) {
      if (!controller.signal.aborted)
        setState({
          busy: false,
          loaded: 0,
          total: null,
          error: error instanceof Error ? error.message : 'Ошибка CSV',
          from,
          to,
        });
    } finally {
      if (active.current === controller) active.current = null;
    }
  }
  return (
    <Box sx={{ maxWidth: '100%' }}>
      <Tooltip
        title={
          from && to
            ? `Выгрузить ${exactTime(from)} — ${exactTime(to)}`
            : 'Дождитесь загрузки истории'
        }
      >
        <span>
          <Button
            variant="outlined"
            size="small"
            onClick={() => {
              void save();
            }}
            disabled={disabled || !from || !to || state.busy}
          >
            Скачать CSV
          </Button>
        </span>
      </Tooltip>
      {state.busy && (
        <Button
          size="small"
          onClick={() => {
            active.current?.abort();
            active.current = null;
            setState({ busy: false, loaded: 0, total: null, message: 'Выгрузка отменена' });
          }}
        >
          Отменить
        </Button>
      )}
      {state.busy && (
        <Box role="status" sx={{ mt: 1 }}>
          <Typography variant="caption">
            {state.loaded
              ? `${bytes(state.loaded)}${state.total === null ? '' : ` из ${bytes(state.total)}`}`
              : 'Готовим CSV…'}
          </Typography>
          <LinearProgress
            variant={state.total ? 'determinate' : 'indeterminate'}
            value={state.total ? (state.loaded / state.total) * 100 : undefined}
          />
        </Box>
      )}
      {(state.busy || state.message) && state.from && (
        <Typography
          variant="caption"
          component="p"
          color="text.secondary"
          title={`${exactTime(state.from)} — ${exactTime(state.to)}`}
        >
          {state.message ?? 'Выгрузка'} · {dateTime(state.from, true)} — {dateTime(state.to, true)}
        </Typography>
      )}
      {state.error && (
        <Alert severity="error" sx={{ mt: 1 }}>
          CSV не сохранён: {state.error}. Повторите попытку.
        </Alert>
      )}
    </Box>
  );
}
