CREATE TABLE IF NOT EXISTS schedule_days (
  date_local TEXT PRIMARY KEY,
  status TEXT NOT NULL,
  source TEXT NOT NULL DEFAULT 'YASNO'
);
