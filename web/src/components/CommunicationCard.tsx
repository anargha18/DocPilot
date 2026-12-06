import { BadgeCheck, Check, ChevronDown, CircleAlert, History, Mail, Pencil, Quote, RotateCcw, Send, Share2, X } from 'lucide-react'
import { useState } from 'react'
import { errorMessage } from '../api/errors'
import { useCommunicationAction, useEditCommunication, useRevisions } from '../api/queries'
import type { CommunicationResponse } from '../api/types'
import { cn } from '../lib/cn'
import { formatDateTime, formatRelative, promptLabel } from '../lib/format'
import { CommunicationStatusBadge } from './StatusBadge'
import { Alert, Button, Card, Field, Input, Skeleton, Spinner, Textarea } from './ui'

export const SOCIAL_MAX_CHARS = 280

export function CommunicationCard({ communication }: { communication: CommunicationResponse }) {
  const isEmail = communication.type === 'EMAIL'
  const Icon = isEmail ? Mail : Share2
  const [editing, setEditing] = useState(false)
  const [showHistory, setShowHistory] = useState(false)

  return (
    <Card>
      <div className="flex flex-wrap items-center gap-3 border-b border-slate-100 px-5 py-3">
        <Icon aria-hidden className="size-4 text-slate-500" />
        <h3 className="text-sm font-semibold text-slate-900">{isEmail ? 'Email' : 'Social post'}</h3>
        <CommunicationStatusBadge status={communication.status} />
        <span className="ml-auto text-xs text-slate-500" title={formatDateTime(communication.createdAt)}>
          Requested {formatRelative(communication.createdAt)}
        </span>
      </div>
      <div className="space-y-4 px-5 py-4">
        {editing ? (
          <EditForm communication={communication} onDone={() => setEditing(false)} />
        ) : (
          <>
            <Content communication={communication} />
            <Sources communication={communication} />
            <StatusDetails communication={communication} />
            <Actions communication={communication} onEdit={() => setEditing(true)} />
          </>
        )}
        {communication.editCount > 0 && !editing ? (
          <div className="border-t border-slate-100 pt-3">
            <Button
              variant="ghost"
              size="sm"
              icon={<History aria-hidden className="size-4" />}
              aria-expanded={showHistory}
              onClick={() => setShowHistory((open) => !open)}
            >
              {showHistory ? 'Hide history' : 'Show generated version'}
            </Button>
            {showHistory ? <Revisions communicationId={communication.id} /> : null}
          </div>
        ) : null}
      </div>
    </Card>
  )
}

function Content({ communication }: { communication: CommunicationResponse }) {
  if (communication.body === null) {
    if (communication.status === 'GENERATION_FAILED') {
      return null
    }
    return (
      <div className="space-y-2" aria-label="Draft is being written">
        <Spinner label="Writing the draft…" />
        <Skeleton className="h-3.5 w-full" />
        <Skeleton className="h-3.5 w-11/12" />
        <Skeleton className="h-3.5 w-3/4" />
      </div>
    )
  }
  return (
    <div className={cn('space-y-2', communication.status === 'REJECTED' && 'opacity-60')}>
      {communication.subject ? (
        <p className="text-sm">
          <span className="text-slate-500">Subject: </span>
          <span className="font-medium text-slate-900">{communication.subject}</span>
        </p>
      ) : null}
      <p className="text-sm leading-relaxed whitespace-pre-wrap text-slate-700">{communication.body}</p>
      {communication.type === 'SOCIAL' ? (
        <p className="text-xs text-slate-400">
          {communication.body.length} / {SOCIAL_MAX_CHARS} characters
        </p>
      ) : null}
    </div>
  )
}

/** Evidence for the generated text (Phase 7): which chunks of the document it is based on. */
function Sources({ communication }: { communication: CommunicationResponse }) {
  const [open, setOpen] = useState(false)
  if (communication.body === null) return null
  const citations = communication.citations
  const unverified = citations.filter((citation) => !citation.verified).length
  return (
    <div className="rounded-lg bg-slate-50 px-3 py-2 ring-1 ring-slate-200">
      <button
        type="button"
        className="flex w-full items-center gap-2 text-left text-xs text-slate-600"
        aria-expanded={open}
        disabled={citations.length === 0}
        onClick={() => setOpen((value) => !value)}
      >
        <Quote aria-hidden className="size-3.5 text-slate-400" />
        <span className="font-medium">
          {citations.length === 0 ? 'No sources cited' : `${citations.length} ${citations.length === 1 ? 'source' : 'sources'}`}
        </span>
        {unverified > 0 ? <span className="text-amber-700">· {unverified} not found word for word</span> : null}
        {communication.model ? (
          <span className="ml-auto truncate text-slate-400" title={communication.promptVersion ?? undefined}>
            {communication.model}
            {communication.promptVersion ? ` · ${promptLabel(communication.promptVersion)}` : ''}
          </span>
        ) : null}
        {citations.length > 0 ? (
          <ChevronDown aria-hidden className={cn('size-3.5 shrink-0 text-slate-400 transition', open && 'rotate-180')} />
        ) : null}
      </button>
      {open ? (
        <ul className="mt-2 space-y-2" aria-label="Sources">
          {communication.editCount > 0 ? (
            <li className="text-xs text-slate-500">Sources refer to the generated version, before your edit.</li>
          ) : null}
          {citations.map((citation, index) => (
            <li key={index} className="flex gap-2 text-sm">
              <span
                className="h-fit shrink-0 rounded bg-white px-1.5 py-0.5 font-mono text-xs text-slate-600 ring-1 ring-slate-200"
                title={`Part ${citation.chunkIndex + 1} of the document`}
              >
                {citation.sourceId}
              </span>
              <span className="text-slate-700">“{citation.quote}”</span>
              {citation.verified ? (
                <BadgeCheck aria-label="Quote found in the document" className="size-4 shrink-0 text-emerald-600" />
              ) : (
                <CircleAlert aria-label="Quote not found word for word in the document" className="size-4 shrink-0 text-amber-600" />
              )}
            </li>
          ))}
        </ul>
      ) : null}
    </div>
  )
}

function StatusDetails({ communication }: { communication: CommunicationResponse }) {
  switch (communication.status) {
    case 'GENERATION_FAILED':
      return (
        <Alert>
          The draft could not be generated{communication.failureReason ? `: ${communication.failureReason}` : '.'}
        </Alert>
      )
    case 'APPROVED':
    case 'SENDING':
      return <Alert tone="info">Approved. Delivery is in progress…</Alert>
    case 'SENT':
      if (communication.deliverySimulated) {
        // F-20: the X simulator publishes nothing; never present that as a real post
        return (
          <Alert tone="info">
            <span className="font-medium">Simulated delivery:</span> not published to {communication.destination ?? 'X'}.
            The X integration runs in simulator mode{communication.externalId ? ` · reference ${communication.externalId}` : ''}.
          </Alert>
        )
      }
      return (
        <Alert tone="success">
          Sent {communication.sentAt ? formatRelative(communication.sentAt) : ''}
          {communication.destination ? ` to ${communication.destination}` : ''}
          {communication.externalId ? ` · reference ${communication.externalId}` : ''}
        </Alert>
      )
    case 'FAILED':
      return (
        <Alert>
          Delivery failed after {communication.deliveryAttempts}{' '}
          {communication.deliveryAttempts === 1 ? 'attempt' : 'attempts'}
          {communication.failureReason ? `: ${communication.failureReason}` : '.'}
        </Alert>
      )
    default:
      return null
  }
}

function Actions({ communication, onEdit }: { communication: CommunicationResponse; onEdit: () => void }) {
  const approve = useCommunicationAction(communication, 'approve')
  const reject = useCommunicationAction(communication, 'reject')
  const retry = useCommunicationAction(communication, 'retry')
  const [confirming, setConfirming] = useState(false)
  const error = approve.error ?? reject.error ?? retry.error

  if (communication.status === 'GENERATION_FAILED') {
    return (
      <div className="space-y-3">
        {error ? <Alert>{errorMessage(error)}</Alert> : null}
        <Button variant="secondary" icon={<RotateCcw aria-hidden className="size-4" />} loading={retry.isPending} onClick={() => retry.mutate()}>
          Try again
        </Button>
      </div>
    )
  }
  if (communication.status !== 'DRAFT') {
    return null
  }

  const busy = approve.isPending || reject.isPending
  const target = communication.type === 'EMAIL' ? 'email' : 'post'

  return (
    <div className="space-y-3">
      {error ? <Alert>{errorMessage(error)}</Alert> : null}
      {confirming ? (
        // Approval sends the text: ask once more (requirements: explicit approval before execution). Keys keep React
        // from reusing the Reject button's element for "Approve and send" (it would fade from red to indigo).
        <div key="confirm" className="flex flex-wrap items-center gap-2 rounded-lg bg-amber-50 px-3 py-2 ring-1 ring-amber-200">
          <p className="mr-auto text-sm text-amber-900">Send this {target} now? This cannot be undone.</p>
          <Button variant="secondary" size="sm" onClick={() => setConfirming(false)} disabled={busy}>
            Cancel
          </Button>
          <Button size="sm" icon={<Send aria-hidden className="size-4" />} loading={approve.isPending} onClick={() => approve.mutate()}>
            Approve and send
          </Button>
        </div>
      ) : (
        <div key="actions" className="flex flex-wrap items-center gap-2">
          <Button icon={<Check aria-hidden className="size-4" />} onClick={() => setConfirming(true)} disabled={busy}>
            Approve…
          </Button>
          {communication.editCount === 0 ? (
            <Button variant="secondary" icon={<Pencil aria-hidden className="size-4" />} onClick={onEdit} disabled={busy}>
              Edit
            </Button>
          ) : (
            <span className="text-xs text-slate-500">Edited once · no further edits</span>
          )}
          <Button variant="danger" icon={<X aria-hidden className="size-4" />} loading={reject.isPending} disabled={busy} onClick={() => reject.mutate()}>
            Reject
          </Button>
        </div>
      )}
    </div>
  )
}

function EditForm({ communication, onDone }: { communication: CommunicationResponse; onDone: () => void }) {
  const isEmail = communication.type === 'EMAIL'
  const edit = useEditCommunication(communication)
  const [subject, setSubject] = useState(communication.subject ?? '')
  const [body, setBody] = useState(communication.body ?? '')
  const length = body.trim().length
  const tooLong = !isEmail && length > SOCIAL_MAX_CHARS
  const invalid = length === 0 || tooLong || (isEmail && subject.trim().length === 0)

  const save = () =>
    edit.mutate(isEmail ? { subject: subject.trim(), body: body.trim() } : { body: body.trim() }, { onSuccess: onDone })

  return (
    <form
      className="space-y-4"
      onSubmit={(event) => {
        event.preventDefault()
        if (!invalid) save()
      }}
    >
      <Alert tone="info">You can edit a draft once. After saving, it can only be approved or rejected.</Alert>
      {isEmail ? (
        <Field label="Subject" htmlFor={`subject-${communication.id}`}>
          <Input id={`subject-${communication.id}`} value={subject} onChange={(event) => setSubject(event.target.value)} />
        </Field>
      ) : null}
      <Field
        label={isEmail ? 'Body' : 'Post'}
        htmlFor={`body-${communication.id}`}
        error={tooLong ? `Too long: ${length} / ${SOCIAL_MAX_CHARS} characters` : undefined}
        hint={isEmail ? undefined : `${length} / ${SOCIAL_MAX_CHARS} characters`}
      >
        <Textarea
          id={`body-${communication.id}`}
          value={body}
          rows={isEmail ? 10 : 4}
          aria-invalid={tooLong || undefined}
          aria-describedby={`body-${communication.id}-message`}
          onChange={(event) => setBody(event.target.value)}
        />
      </Field>
      {edit.isError ? <Alert>{errorMessage(edit.error)}</Alert> : null}
      <div className="flex gap-2">
        <Button type="submit" loading={edit.isPending} disabled={invalid}>
          Save edit
        </Button>
        <Button variant="secondary" onClick={onDone} disabled={edit.isPending}>
          Cancel
        </Button>
      </div>
    </form>
  )
}

function Revisions({ communicationId }: { communicationId: string }) {
  const revisions = useRevisions(communicationId, true)
  if (revisions.isPending) return <Spinner className="mt-3" />
  if (revisions.isError) return <Alert className="mt-3">{errorMessage(revisions.error)}</Alert>
  return (
    <ol className="mt-3 space-y-3">
      {revisions.data.map((revision) => (
        <li key={revision.revisionNumber} className="rounded-lg bg-slate-50 p-3 ring-1 ring-slate-200">
          <p className="mb-1 text-xs font-medium text-slate-500">
            {revision.source === 'GENERATED' ? 'Generated by DocPilot' : 'Your edit'} · {formatDateTime(revision.createdAt)}
          </p>
          {revision.subject ? <p className="text-sm font-medium text-slate-900">{revision.subject}</p> : null}
          <p className="text-sm whitespace-pre-wrap text-slate-700">{revision.body}</p>
        </li>
      ))}
    </ol>
  )
}
