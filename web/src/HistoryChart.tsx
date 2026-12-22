import { useEffect, useRef, useState } from 'react';
import { Box, Paper, Typography } from '@mui/material';
import { dateTime, exactTime, percent, segments, series } from './format.ts';
import type { HistoryWindow } from './model.ts';

export function HistoryChart({
  data,
  metric,
  staleSeconds,
}: {
  data: HistoryWindow;
  metric: 'cpu' | 'ram';
  staleSeconds: number;
}) {
  const container = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(600);
  const [selected, setSelected] = useState<string | null>(null);
  useEffect(() => {
    const observer = new ResizeObserver((entries) =>
      setWidth(Math.max(250, entries[0].contentRect.width)),
    );
    if (container.current) observer.observe(container.current);
    return () => observer.disconnect();
  }, []);
  const title = metric === 'cpu' ? 'Загрузка CPU' : 'Доступная память';
  const unit = metric === 'cpu' ? '%' : 'GB';
  const points = series(data.items, metric);
  const known = points.filter((p) => p.value !== null);
  const max = metric === 'cpu' ? 100 : Math.max(1, ...known.map((p) => p.value!)) * 1.15;
  const from = Date.parse(data.from),
    to = Date.parse(data.to);
  const left = 44,
    right = width - 18,
    top = 18,
    bottom = 178;
  const x = (at: number) => left + ((at - from) / (to - from)) * (right - left);
  const y = (value: number) => bottom - (value / max) * (bottom - top);
  const found =
    selected === null
      ? points.length - 1
      : data.items.findIndex((item) => item.measurement.measurementId === selected);
  const index = Math.max(0, found);
  const point = points[index];
  const value =
    !point || point.value === null
      ? 'Нет данных'
      : metric === 'cpu'
        ? percent(point.value)
        : `${point.value.toLocaleString('ru-RU', { maximumFractionDigits: 2 })} GB`;
  const color = metric === 'cpu' ? '#2563a6' : '#008575';
  const ticks = width < 450 ? 2 : 4;
  const inspect = (event: React.PointerEvent<SVGSVGElement>) => {
    if (!points.length) return;
    const at =
      from +
      ((event.clientX - event.currentTarget.getBoundingClientRect().left - left) / (right - left)) *
        (to - from);
    let lo = 0,
      hi = points.length - 1;
    while (lo < hi) {
      const mid = Math.floor((lo + hi) / 2);
      if (points[mid].at < at) lo = mid + 1;
      else hi = mid;
    }
    if (lo > 0 && Math.abs(points[lo - 1].at - at) < Math.abs(points[lo].at - at)) lo--;
    setSelected(data.items[lo].measurement.measurementId);
  };
  return (
    <Paper variant="outlined" sx={{ p: 2, minWidth: 0, height: 332 }}>
      <Typography variant="h6" component="h3">
        {title}
      </Typography>
      <Typography
        variant="body2"
        color="text.secondary"
        sx={{ minHeight: 24, mt: 0.5 }}
        aria-live="off"
      >
        {point
          ? `${dateTime(new Date(point.at).toISOString(), true)} · ${value}`
          : 'В этом периоде измерений нет'}
      </Typography>
      <Box
        ref={container}
        tabIndex={points.length ? 0 : -1}
        role="slider"
        aria-disabled={!points.length}
        aria-label={`Точки: ${title}`}
        aria-valuemin={0}
        aria-valuemax={Math.max(points.length - 1, 0)}
        aria-valuenow={index}
        aria-valuetext={
          point ? `${exactTime(new Date(point.at).toISOString())}, ${value}` : 'Нет измерений'
        }
        onKeyDown={(event) => {
          if (!points.length) return;
          let next = index;
          if (event.key === 'Home') next = 0;
          else if (event.key === 'End') next = points.length - 1;
          else if (['ArrowLeft', 'ArrowDown'].includes(event.key)) next--;
          else if (['ArrowRight', 'ArrowUp'].includes(event.key)) next++;
          else if (event.key === 'PageUp') next += 10;
          else if (event.key === 'PageDown') next -= 10;
          else return;
          event.preventDefault();
          setSelected(
            data.items[Math.max(0, Math.min(points.length - 1, next))].measurement.measurementId,
          );
        }}
        sx={{
          borderRadius: 1,
          '&:focus-visible': {
            outline: '2px solid',
            outlineColor: 'primary.main',
            outlineOffset: 3,
          },
          '&:focus-within + .chart-help': { visibility: 'visible' },
        }}
      >
        <svg
          width="100%"
          height="220"
          viewBox={`0 0 ${width} 220`}
          role="img"
          aria-label={`${title}, ${unit}, время приёма сервером`}
          onPointerMove={inspect}
          onPointerDown={inspect}
        >
          <desc>
            Неизвестные значения и разрывы связи не соединяются линией. Точные значения доступны
            наведением, касанием и клавишами стрелок, Home и End.
          </desc>
          <text x="3" y="12" fontSize="11" fill="#526579">
            {unit}
          </text>
          {[0, 0.5, 1].map((f) => (
            <g key={f}>
              <line x1={left} x2={right} y1={y(max * f)} y2={y(max * f)} stroke="#e1e8ef" />
              <text x={left - 7} y={y(max * f) + 4} textAnchor="end" fontSize="11" fill="#526579">
                {(max * f).toLocaleString('ru-RU', { maximumFractionDigits: 1 })}
              </text>
            </g>
          ))}
          {Array.from({ length: ticks + 1 }, (_, i) => (
            <text
              key={i}
              x={left + ((right - left) * i) / ticks}
              y="200"
              textAnchor={i === 0 ? 'start' : i === ticks ? 'end' : 'middle'}
              fontSize="11"
              fill="#526579"
            >
              {new Intl.DateTimeFormat('ru-RU', { hour: '2-digit', minute: '2-digit' }).format(
                new Date(from + ((to - from) * i) / ticks),
              )}
            </text>
          ))}
          {segments(points, staleSeconds * 1000).map((part, i) =>
            part.length === 1 ? (
              <circle key={i} cx={x(part[0].at)} cy={y(part[0].value!)} r="3" fill={color} />
            ) : (
              <path
                key={i}
                d={part
                  .map((p, j) => `${j ? 'L' : 'M'}${x(p.at).toFixed(2)},${y(p.value!).toFixed(2)}`)
                  .join(' ')}
                fill="none"
                stroke={color}
                strokeWidth="2.5"
              />
            ),
          )}
          {point && point.value !== null && (
            <g>
              <line
                x1={x(point.at)}
                x2={x(point.at)}
                y1={top}
                y2={bottom}
                stroke={color}
                strokeDasharray="3 4"
                opacity=".4"
              />
              <circle
                cx={x(point.at)}
                cy={y(point.value)}
                r="4"
                fill={color}
                stroke="white"
                strokeWidth="2"
              />
            </g>
          )}
          {!known.length && (
            <text x={(left + right) / 2} y="100" textAnchor="middle" fontSize="13" fill="#526579">
              {points.length ? 'Показатель недоступен' : 'Нет измерений'}
            </text>
          )}
        </svg>
      </Box>
      <Typography
        className="chart-help"
        variant="caption"
        color="text.secondary"
        sx={{ display: 'block', height: 18, visibility: 'hidden' }}
      >
        ← → выбор точки · Home / End
      </Typography>
    </Paper>
  );
}
