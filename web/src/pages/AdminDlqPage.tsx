import { Inbox, RotateCcw } from 'lucide-react'
import { useState } from 'react'
import { errorMessage } from '../api/errors'
import { DLQ_TOPICS, useDlqMessages, useReplayDlq } from '../api/queries'
import type { DlqMessage } from '../api/types'
import { Alert, Button, Card, CardHeader, EmptyState, Field, Select, Skeleton } from '../components/ui'
import { formatDateTime } from '../lib/format'

const MAX_MESSAGES = 50

/** Dead-letter queues: inspect messages whose retries ran out and send them back for processing (ADMIN only). */
export function AdminDlqPage() {
  const [topic, setTopic] = useState(DLQ_TOPICS[0]!)
  const messages = useDlqMessages(topic, MAX_MESSAGES)
  const replay = useReplayDlq()
  const [confirming, setConfirming] = useState(false)

  const replayAll = () =>
    replay.mutate(
      { topic, targetTopic: topic.replace(/\.dlq$/, ''), maxRecords: MAX_MESSAGES },
      { onSettled: () => setConfirming(false) },
    )

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold text-slate-900">Dead letters</h1>
        <p className="mt-1 text-sm text-slate-500">
          Messages that failed after every retry. Fix the cause first, then replay them.
        </p>
      </div>
      <Card>
        <CardHeader
          title="Queue"
          actions={
            confirming ? (
              <>
                <span className="text-sm text-slate-600">Replay up to {MAX_MESSAGES} messages?</span>
                <Button variant="secondary" size="sm" onClick={() => setConfirming(false)}>
                  Cancel
                </Button>
                <Button size="sm" loading={replay.isPending} onClick={replayAll}>
                  Replay
                </Button>
              </>
            ) : (
              <Button
                variant="secondary"
                size="sm"
                icon={<RotateCcw aria-hidden className="size-4" />}
                disabled={!messages.data?.length}
                onClick={() => setConfirming(true)}
              >
                Replay all
              </Button>
            )
          }
        />
        <div className="space-y-4 px-5 py-4">
          <div className="max-w-xs">
            <Field label="Topic" htmlFor="dlq-topic">
              <Select id="dlq-topic" value={topic} onChange={(event) => setTopic(event.target.value)}>
                {DLQ_TOPICS.map((option) => (
                  <option key={option}>{option}</option>
                ))}
              </Select>
            </Field>
          </div>
          {replay.isSuccess ? (
            <Alert tone="success">
              Replayed {replay.data.replayedCount} {replay.data.replayedCount === 1 ? 'message' : 'messages'} to{' '}
              {replay.data.targetTopic}.
            </Alert>
          ) : null}
          {replay.isError ? <Alert>{errorMessage(replay.error)}</Alert> : null}
          {messages.isPending ? (
            <Skeleton className="h-24" />
          ) : messages.isError ? (
            <Alert>{errorMessage(messages.error)}</Alert>
          ) : messages.data.length === 0 ? (
            <EmptyState icon={<Inbox className="size-6" />} title="Nothing here">
              No dead letters in {topic}.
            </EmptyState>
          ) : (
            <ul className="divide-y divide-slate-100 rounded-lg ring-1 ring-slate-200">
              {messages.data.map((message) => (
                <DlqRow key={`${message.partition}-${message.offset}`} message={message} />
              ))}
            </ul>
          )}
        </div>
      </Card>
    </div>
  )
}

function DlqRow({ message }: { message: DlqMessage }) {
  const error = message.headers?.['kafka_dlt-exception-message'] ?? message.headers?.['kafka_dlt-exception-cause-fqcn']
  return (
    <li className="space-y-1 px-4 py-3">
      <div className="flex flex-wrap gap-x-4 gap-y-1 text-xs text-slate-500">
        <span>
          partition {message.partition} · offset {message.offset}
        </span>
        {message.timestamp ? <span>{formatDateTime(new Date(message.timestamp).toISOString())}</span> : null}
        {message.key ? <span className="font-mono">key {message.key}</span> : null}
      </div>
      {error ? <p className="text-sm text-red-700">{String(error)}</p> : null}
      <details>
        <summary className="cursor-pointer text-xs font-medium text-slate-600">Payload</summary>
        <pre className="mt-2 max-h-60 overflow-auto rounded bg-slate-900 p-3 font-mono text-xs text-slate-100">
          {message.payload}
        </pre>
      </details>
    </li>
  )
}
