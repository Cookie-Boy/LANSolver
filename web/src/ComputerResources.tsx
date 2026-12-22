import { useState } from 'react';
import {
  Accordion,
  AccordionDetails,
  AccordionSummary,
  Alert,
  Box,
  Button,
  Checkbox,
  Chip,
  Collapse,
  FormControlLabel,
  LinearProgress,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Tooltip,
  Typography,
} from '@mui/material';
import type { Filesystem, NodeState } from './model.ts';
import type { WarningSettings } from './presentation.ts';
import { diskWarningEnabled, isServiceVolume } from './presentation.ts';
import { availableRatio, bytes, exactTime, percent, relativeTime } from './format.ts';

export function Stamp({ value, now }: { value?: string | null; now: number }) {
  return (
    <Tooltip title={exactTime(value)}>
      <Box
        component="time"
        dateTime={value ?? undefined}
        tabIndex={value ? 0 : undefined}
        sx={{ fontSize: 'inherit', color: 'inherit' }}
      >
        {relativeTime(value, now)}
      </Box>
    </Tooltip>
  );
}
export function ComputerStatus({
  node,
  now,
  unconfirmed = false,
}: {
  node: NodeState;
  now: number;
  unconfirmed?: boolean;
}) {
  return (
    <Stack
      direction="row"
      sx={{
        gap: 0.8,
        alignItems: 'center',
        flexWrap: 'wrap',
        color: !unconfirmed && node.freshness === 'fresh' ? 'success.dark' : 'text.secondary',
      }}
    >
      <Box
        aria-hidden="true"
        sx={{
          width: 7,
          height: 7,
          borderRadius: '50%',
          bgcolor: !unconfirmed && node.freshness === 'fresh' ? 'success.main' : 'text.disabled',
        }}
      />
      <Typography variant="body2">
        {unconfirmed
          ? 'Обновление не подтверждено'
          : node.freshness === 'fresh'
            ? 'Передаёт данные'
            : 'Нет свежих данных'}{' '}
        · <Stamp value={node.lastReceivedAt} now={now} />
      </Typography>
    </Stack>
  );
}
export function Problems({ messages }: { messages: string[] }) {
  if (!messages.length) return null;
  return (
    <Box
      sx={{
        mt: 2,
        py: 1,
        px: 1.5,
        borderLeft: '3px solid',
        borderColor: 'warning.main',
        bgcolor: '#fff8ec',
        borderRadius: 1,
      }}
    >
      {messages.map((message) => (
        <Typography
          key={message}
          variant="body2"
          sx={{ color: '#794700', overflowWrap: 'anywhere' }}
        >
          ⚠ {message}
        </Typography>
      ))}
    </Box>
  );
}
function AvailabilityBar({
  available,
  total,
  name,
}: {
  available?: number | null;
  total?: number | null;
  name: string;
}) {
  const ratio = availableRatio(available, total);
  return ratio === null ? null : (
    <Box sx={{ mt: 0.8, maxWidth: 250 }}>
      <LinearProgress
        variant="determinate"
        value={Math.max(0, Math.min(100, ratio))}
        color="secondary"
        aria-label={`${name}: доля доступного объёма`}
        sx={{ height: 4, borderRadius: 2 }}
      />
      <Typography variant="caption" color="text.secondary">
        Доступно {percent(ratio)}
      </Typography>
    </Box>
  );
}
export function ResourceSummary({ node, flush = false }: { node: NodeState; flush?: boolean }) {
  const m = node.latest?.measurement;
  const primary = m?.filesystems?.filter((f) => !isServiceVolume(node, f));
  const serviceCount = (m?.filesystems?.length ?? 0) - (primary?.length ?? 0);
  return (
    <Box
      sx={{
        display: 'grid',
        gridTemplateColumns: { xs: '1fr 1fr', md: '1fr 1.15fr 1.25fr' },
        gap: { xs: 2, md: 4 },
        mt: flush ? 0 : 2.5,
      }}
    >
      <Box>
        <Typography variant="body2" color="text.secondary" sx={{ minHeight: { xs: 40, sm: 20 } }}>
          Загрузка CPU
        </Typography>
        <Typography
          variant="h4"
          component="div"
          sx={{ my: 0.5, fontVariantNumeric: 'tabular-nums' }}
        >
          {m?.cpu.usagePercent == null ? '—' : percent(m.cpu.usagePercent)}
        </Typography>
        <Typography variant="caption" color="text.secondary">
          {m?.cpu.usagePercent == null
            ? 'Нет значения'
            : `за ${(m.cpu.sampleDurationMs / 1000).toLocaleString('ru-RU', { maximumFractionDigits: 1 })} с`}
        </Typography>
      </Box>
      <Box>
        <Typography variant="body2" color="text.secondary" sx={{ minHeight: { xs: 40, sm: 20 } }}>
          Доступная память
        </Typography>
        <Typography
          variant="h4"
          component="div"
          sx={{ my: 0.5, fontVariantNumeric: 'tabular-nums' }}
        >
          {m?.memory.availableBytes == null ? '—' : bytes(m.memory.availableBytes)}
        </Typography>
        <Typography variant="caption" color="text.secondary">
          {m?.memory.totalBytes == null
            ? 'Общий объём неизвестен'
            : `из ${bytes(m.memory.totalBytes)}`}
        </Typography>
        <AvailabilityBar
          available={m?.memory.availableBytes}
          total={m?.memory.totalBytes}
          name="Память"
        />
      </Box>
      <Box sx={{ gridColumn: { xs: '1 / -1', md: 'auto' }, minWidth: 0 }}>
        <Typography variant="body2" color="text.secondary">
          Доступно на дисках
        </Typography>
        {primary == null ? (
          <Typography sx={{ mt: 0.5 }} color="text.secondary">
            Нет значений
          </Typography>
        ) : !primary.length ? (
          <Typography sx={{ mt: 0.5 }} color="text.secondary">
            Основных дисков нет
          </Typography>
        ) : (
          primary.slice(0, 3).map((f) => (
            <Box key={f.mountPoint} sx={{ mt: 0.5 }}>
              <Stack direction="row" sx={{ justifyContent: 'space-between', gap: 1 }}>
                <Typography sx={{ overflowWrap: 'anywhere' }}>{f.mountPoint}</Typography>
                <Typography sx={{ fontWeight: 650, whiteSpace: 'nowrap' }}>
                  {f.availableBytes == null ? '—' : bytes(f.availableBytes)}
                </Typography>
              </Stack>
              <AvailabilityBar
                available={f.availableBytes}
                total={f.totalBytes}
                name={`Диск ${f.mountPoint}`}
              />
            </Box>
          ))
        )}
        {primary && primary.length > 3 && (
          <Typography variant="caption" color="text.secondary">
            Ещё основных дисков: {primary.length - 3}
          </Typography>
        )}
        {serviceCount > 0 && (
          <Typography variant="caption" color="text.secondary">
            Служебных разделов: {serviceCount} · в подробностях дисков
          </Typography>
        )}
      </Box>
    </Box>
  );
}
function DiskRow({
  node,
  disk,
  settings,
  setDiskRule,
}: {
  node: NodeState;
  disk: Filesystem;
  settings: WarningSettings;
  setDiskRule: (id: string, mount: string, enabled: boolean) => void;
}) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <TableRow>
        <TableCell sx={{ pl: 0, overflowWrap: 'anywhere', width: '40%' }}>
          <Button
            size="small"
            onClick={() => setOpen(!open)}
            aria-expanded={open}
            aria-controls={`disk-${encodeURIComponent(node.nodeId + disk.mountPoint)}`}
            aria-label={`Подробнее о диске ${disk.mountPoint}`}
            sx={{
              px: 0.5,
              ml: -0.5,
              textAlign: 'left',
              overflowWrap: 'anywhere',
              justifyContent: 'flex-start',
              maxWidth: '100%',
            }}
          >
            {disk.mountPoint}{' '}
            <Box component="span" sx={{ ml: 1 }}>
              {open ? '⌃' : '⌄'}
            </Box>
          </Button>
        </TableCell>
        <TableCell align="right" sx={{ whiteSpace: 'nowrap' }}>
          {disk.availableBytes == null ? '—' : bytes(disk.availableBytes)}
        </TableCell>
        <TableCell align="right" sx={{ pr: 0, whiteSpace: 'nowrap' }}>
          {disk.totalBytes == null ? '—' : bytes(disk.totalBytes)}
        </TableCell>
      </TableRow>
      <TableRow>
        <TableCell colSpan={3} sx={{ p: 0, border: 0 }}>
          <Collapse in={open}>
            <Box id={`disk-${encodeURIComponent(node.nodeId + disk.mountPoint)}`} sx={{ py: 2 }}>
              <Typography variant="body2" color="text.secondary" sx={{ overflowWrap: 'anywhere' }}>
                Устройство: {disk.device ?? '—'} · Тип: {disk.fsType ?? '—'} · Свободно:{' '}
                {disk.freeBytes == null ? '—' : bytes(disk.freeBytes)}
              </Typography>
              {isServiceVolume(node, disk) && (
                <Chip size="small" label="Служебный EFI-раздел" sx={{ mt: 1 }} />
              )}
              <FormControlLabel
                sx={{ display: 'flex', mt: 1, ml: -1 }}
                control={
                  <Checkbox
                    size="small"
                    checked={diskWarningEnabled(settings, node, disk)}
                    onChange={(_, checked) => setDiskRule(node.nodeId, disk.mountPoint, checked)}
                  />
                }
                label={
                  <Typography variant="body2">
                    Предупреждать о месте на {disk.mountPoint}
                  </Typography>
                }
              />
              <Typography variant="caption" color="text.secondary">
                Только {node.info.hostname}, диск {disk.mountPoint}. Отбор и выгрузка сохраняют этот
                диск.
              </Typography>
            </Box>
          </Collapse>
        </TableCell>
      </TableRow>
    </>
  );
}
export function Disks({
  node,
  settings,
  setDiskRule,
}: {
  node: NodeState;
  settings: WarningSettings;
  setDiskRule: (id: string, mount: string, enabled: boolean) => void;
}) {
  const volumes = node.latest?.measurement.filesystems;
  if (volumes == null) return <Alert severity="info">Сведения о дисках пока недоступны.</Alert>;
  if (!volumes.length) return <Typography color="text.secondary">Локальных дисков нет.</Typography>;
  function table(items: Filesystem[]) {
    return (
      <Table size="small" aria-label="Диски компьютера">
        <TableHead>
          <TableRow>
            <TableCell sx={{ pl: 0 }}>Диск</TableCell>
            <TableCell align="right">Доступно</TableCell>
            <TableCell align="right" sx={{ pr: 0 }}>
              Всего
            </TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {items.map((disk) => (
            <DiskRow
              key={disk.mountPoint}
              node={node}
              disk={disk}
              settings={settings}
              setDiskRule={setDiskRule}
            />
          ))}
        </TableBody>
      </Table>
    );
  }
  const primary = volumes.filter((f) => !isServiceVolume(node, f)),
    service = volumes.filter((f) => isServiceVolume(node, f));
  return (
    <>
      {primary.length > 0 && table(primary)}
      {service.length > 0 && (
        <Accordion disableGutters elevation={0} sx={{ mt: 1, '&:before': { display: 'none' } }}>
          <AccordionSummary expandIcon={<span>⌄</span>} sx={{ px: 0 }}>
            <Typography variant="body2">Служебные разделы · {service.length}</Typography>
          </AccordionSummary>
          <AccordionDetails sx={{ px: 0 }}>
            <Typography variant="body2" color="text.secondary" sx={{ mb: 1 }}>
              Для EFI-разделов предупреждения о месте по умолчанию отключены. Метрики и участие в
              отборе сохраняются.
            </Typography>
            {table(service)}
          </AccordionDetails>
        </Accordion>
      )}
    </>
  );
}
