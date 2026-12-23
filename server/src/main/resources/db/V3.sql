-- DDL H2 фиксируется отдельно: повтор после прерывания безопасен.
ALTER TABLE jobs ADD COLUMN IF NOT EXISTS deadline_at TIMESTAMP(3) WITH TIME ZONE;
UPDATE jobs SET deadline_at=DATEADD('SECOND',600,created_at) WHERE deadline_at IS NULL;
ALTER TABLE jobs ALTER COLUMN deadline_at SET NOT NULL;
ALTER TABLE assignments ADD COLUMN IF NOT EXISTS deadline_at TIMESTAMP(3) WITH TIME ZONE;
UPDATE assignments SET deadline_at=DATEADD('SECOND',120,assigned_at) WHERE deadline_at IS NULL;
ALTER TABLE assignments ALTER COLUMN deadline_at SET NOT NULL;
CREATE INDEX IF NOT EXISTS jobs_deadline ON jobs(status,deadline_at);
CREATE INDEX IF NOT EXISTS assignments_deadline ON assignments(status,deadline_at);
