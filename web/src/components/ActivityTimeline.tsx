import { errorMessage } from '../api/errors'
import { useActivities } from '../api/queries'
import type { AuditEvent } from '../api/types'
import { formatDateTime, formatRelative, humanize } from '../lib/format'
import { Alert, Card, CardHeader, Skeleton } from './ui'

const LABELS: Partial<Record<AuditEvent['action'], string>> = {
  DOCUMENT_UPLOADED: 'Document uploaded',
  DOCUMENT_ANALYZED: 'Document analysed',
  DOCUMENT_ANALYSIS_FAILED: 'Analysis failed',
  COMMUNICATION_REQUESTED: 'Draft requested',
  COMMUNICATION_GENERATED: 'Draft generated',
  COMMUNICATION_GENERATION_FAILED: 'Draft generation failed',
  COMMUNICATION_EDITED: 'Draft edited',
  COMMUNICATION_APPROVED: 'Draft approved',
  COMMUNICATION_REJECTED: 'Draft rejected',
  COMMUNICATION_SENT: 'Sent',
  COMMUNICATION_DELIVERY_FAILED: 'Delivery attempt failed',
}

const FAILURES = new Set<AuditEvent['action']>([
  'DOCUMENT_ANALYSIS_FAILED',
  'COMMUNICATION_GENERATION_FAILED',
  'COMMUNICATION_DELIVERY_FAILED',
])

/** The document's audit trail (requirement 7: every action, who did it, when). */
export function ActivityTimeline({ documentId }: { documentId: string }) {
  const activities = useActivities(documentId)

  return (
    <Card>
      <CardHeader title="Activity" />
      <div className="px-5 py-4">
        {activities.isPending ? (
          <div className="space-y-3">
            <Skeleton className="h-8" />
            <Skeleton className="h-8" />
          </div>
        ) : activities.isError ? (
          <Alert>{errorMessage(activities.error)}</Alert>
        ) : (
          <ol className="relative space-y-4 border-l border-slate-200 pl-5">
            {activities.data.map((event) => (
              <li key={event.id} className="relative">
                <span
                  aria-hidden
                  className={`absolute top-1.5 -left-[25px] size-2.5 rounded-full ring-4 ring-white ${
                    FAILURES.has(event.action) ? 'bg-red-500' : event.actor === 'system' ? 'bg-slate-300' : 'bg-indigo-500'
                  }`}
                />
                <p className="text-sm font-medium text-slate-900">
                  {LABELS[event.action] ?? humanize(event.action)}
                  {event.entityType === 'COMMUNICATION' && typeof event.details.type === 'string'
                    ? ` · ${event.details.type === 'EMAIL' ? 'email' : 'social post'}`
                    : ''}
                </p>
                <p className="text-xs text-slate-500">
                  {event.actor === 'system' ? 'DocPilot' : event.actor} ·{' '}
                  <time dateTime={event.occurredAt} title={formatDateTime(event.occurredAt)}>
                    {formatRelative(event.occurredAt)}
                  </time>
                </p>
              </li>
            ))}
          </ol>
        )}
      </div>
    </Card>
  )
}
