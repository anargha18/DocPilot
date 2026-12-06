import { LoaderCircle } from 'lucide-react'
import type { CommunicationStatus, DocumentStatus } from '../api/types'
import { cn } from '../lib/cn'

type Tone = 'neutral' | 'progress' | 'success' | 'warning' | 'danger' | 'info'

const tones: Record<Tone, string> = {
  neutral: 'bg-slate-100 text-slate-700 ring-slate-200',
  progress: 'bg-indigo-50 text-indigo-700 ring-indigo-200',
  success: 'bg-emerald-50 text-emerald-700 ring-emerald-200',
  warning: 'bg-amber-50 text-amber-800 ring-amber-200',
  danger: 'bg-red-50 text-red-700 ring-red-200',
  info: 'bg-sky-50 text-sky-700 ring-sky-200',
}

const documentStatus: Record<DocumentStatus, { label: string; tone: Tone; busy?: boolean }> = {
  UPLOADED: { label: 'Queued', tone: 'progress', busy: true },
  PROCESSING: { label: 'Analysing', tone: 'progress', busy: true },
  READY: { label: 'Ready', tone: 'success' },
  FAILED: { label: 'Analysis failed', tone: 'danger' },
}

const communicationStatus: Record<CommunicationStatus, { label: string; tone: Tone; busy?: boolean }> = {
  REQUESTED: { label: 'Queued', tone: 'progress', busy: true },
  GENERATING: { label: 'Generating', tone: 'progress', busy: true },
  GENERATION_FAILED: { label: 'Generation failed', tone: 'danger' },
  DRAFT: { label: 'Draft', tone: 'info' },
  APPROVED: { label: 'Approved', tone: 'progress', busy: true },
  SENDING: { label: 'Sending', tone: 'progress', busy: true },
  SENT: { label: 'Sent', tone: 'success' },
  FAILED: { label: 'Delivery failed', tone: 'danger' },
  REJECTED: { label: 'Rejected', tone: 'neutral' },
}

function Badge({ label, tone, busy }: { label: string; tone: Tone; busy?: boolean | undefined }) {
  return (
    <span
      className={cn(
        'inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-xs font-medium whitespace-nowrap ring-1 ring-inset',
        tones[tone],
      )}
    >
      {busy ? <LoaderCircle aria-hidden className="size-3 animate-spin" /> : null}
      {label}
    </span>
  )
}

export function DocumentStatusBadge({ status }: { status: DocumentStatus }) {
  return <Badge {...documentStatus[status]} />
}

export function CommunicationStatusBadge({ status }: { status: CommunicationStatus }) {
  return <Badge {...communicationStatus[status]} />
}
