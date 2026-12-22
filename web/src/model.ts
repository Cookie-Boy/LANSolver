export interface NodeInfo {
  hostname: string;
  os: 'linux' | 'windows';
  osVersion: string | null;
  architecture: 'amd64';
  logicalCpuCount: number | null;
  collectorVersion: string;
}
export interface Filesystem {
  mountPoint: string;
  device: string | null;
  fsType: string | null;
  totalBytes: number | null;
  freeBytes: number | null;
  availableBytes: number | null;
}
export interface Measurement {
  measurementId: string;
  measuredAt: string;
  cpu: { usagePercent: number | null; sampleDurationMs: number };
  memory: { totalBytes: number | null; availableBytes: number | null; freeBytes: number | null };
  filesystems: Filesystem[] | null;
}
export interface StoredMeasurement {
  receivedAt: string;
  measurement: Measurement;
}
export interface NodeState {
  nodeId: string;
  info: NodeInfo;
  registeredAt: string;
  lastSourceAddress: string | null;
  lastReceivedAt: string | null;
  freshness: 'no_data' | 'fresh' | 'stale';
  latest: StoredMeasurement | null;
}
export interface NodeList {
  evaluatedAt: string;
  staleAfterSeconds: number;
  items: NodeState[];
}
export interface NodeDetail {
  evaluatedAt: string;
  staleAfterSeconds: number;
  node: NodeState;
}
export interface History {
  nodeId: string;
  items: StoredMeasurement[];
  nextCursor: string | null;
}
export interface HistoryWindow {
  from: string;
  to: string;
  items: StoredMeasurement[];
  truncated: boolean;
}
export interface AnalysisMetric {
  mean: number | null;
  knownCount: number;
  unknownCount: number;
  status: 'unavailable' | 'partial' | 'single' | 'observed';
  firstReceivedAt: string | null;
  lastReceivedAt: string | null;
}
export interface AnalysisResult {
  nodeId: string;
  from: string;
  to: string;
  generatedAt: string;
  complete: true;
  totalMeasurements: number;
  firstReceivedAt: string | null;
  lastReceivedAt: string | null;
  gapCount: number;
  maxGapSeconds: number;
  gapThresholdSeconds: number;
  cpu: AnalysisMetric;
  ramAvailable: AnalysisMetric;
}
export interface ResourceBundle {
  history: HistoryWindow;
  analysis: AnalysisResult;
}
