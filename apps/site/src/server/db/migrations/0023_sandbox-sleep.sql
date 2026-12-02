ALTER TABLE "sessions" ADD COLUMN "status_since" timestamp with time zone;--> statement-breakpoint
ALTER TABLE "sessions" ADD COLUMN "sleep_requested_at" timestamp with time zone;--> statement-breakpoint
ALTER TABLE "sessions" ADD COLUMN "slept_at" timestamp with time zone;