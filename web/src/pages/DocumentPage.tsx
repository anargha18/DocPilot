import { ArrowLeft, FileText, MessageSquarePlus } from 'lucide-react'
import { Link, useParams } from 'react-router'
import { errorMessage, isNotFound } from '../api/errors'
import { isProcessing, useCommunications, useDocument, useDocumentEvents } from '../api/queries'
import { ActivityTimeline } from '../components/ActivityTimeline'
import { AnalysisPanel } from '../components/AnalysisPanel'
import { CommunicationCard } from '../components/CommunicationCard'
import { LiveIndicator } from '../components/LiveIndicator'
import { RequestDraftForm } from '../components/RequestDraftForm'
import { DocumentStatusBadge } from '../components/StatusBadge'
import { Alert, Card, CardHeader, EmptyState, Skeleton, Spinner } from '../components/ui'
import { formatBytes, formatDateTime } from '../lib/format'
import { NotFoundPage } from './NotFoundPage'

export function DocumentPage() {
  const { id = '' } = useParams()
  const document = useDocument(id)
  const communications = useCommunications(id)
  const stream = useDocumentEvents(id)

  if (document.isPending) {
    return (
      <div className="space-y-4">
        <Skeleton className="h-8 w-1/2" />
        <Skeleton className="h-40" />
      </div>
    )
  }
  if (document.isError) {
    return isNotFound(document.error) ? <NotFoundPage what="document" /> : <Alert>{errorMessage(document.error)}</Alert>
  }

  const doc = document.data
  const ready = doc.status === 'READY'
  // Newest first; the API returns them in creation order
  const drafts = [...(communications.data ?? [])].reverse()

  return (
    <div className="space-y-6">
      <div>
        <Link to="/documents" className="inline-flex items-center gap-1 text-sm text-slate-500 hover:text-slate-900">
          <ArrowLeft aria-hidden className="size-4" />
          All documents
        </Link>
        <div className="mt-3 flex flex-wrap items-center gap-3">
          <FileText aria-hidden className="size-6 text-slate-400" />
          <h1 className="min-w-0 truncate text-2xl font-semibold text-slate-900">{doc.filename}</h1>
          <DocumentStatusBadge status={doc.status} />
          <span className="ml-auto">
            <LiveIndicator state={stream} />
          </span>
        </div>
        <p className="mt-1 text-sm text-slate-500">
          {formatBytes(doc.fileSize)} · uploaded {formatDateTime(doc.createdAt)}
        </p>
      </div>

      {isProcessing(doc.status) ? (
        <Card className="px-5 py-6">
          <Spinner label="DocPilot is reading and analysing the document. This page updates by itself." />
        </Card>
      ) : null}
      {doc.status === 'FAILED' ? (
        <Alert>The analysis failed{doc.failureReason ? `: ${doc.failureReason}` : '.'} An administrator can retry it.</Alert>
      ) : null}

      <div className="grid gap-6 lg:grid-cols-3">
        <div className="space-y-6 lg:col-span-2">
          {ready ? <AnalysisPanel documentId={doc.id} /> : null}
          {ready ? (
            <Card>
              <CardHeader title="New draft" description="Generated from this document and grounded in its content." />
              <div className="px-5 py-4">
                <RequestDraftForm documentId={doc.id} />
              </div>
            </Card>
          ) : null}
          <section aria-labelledby="drafts-heading" className="space-y-4">
            <h2 id="drafts-heading" className="text-base font-semibold text-slate-900">
              Drafts
            </h2>
            {communications.isError ? <Alert>{errorMessage(communications.error)}</Alert> : null}
            {communications.isPending ? <Skeleton className="h-32" /> : null}
            {communications.data && drafts.length === 0 ? (
              <Card>
                <EmptyState icon={<MessageSquarePlus className="size-6" />} title="No drafts yet">
                  {ready ? 'Choose email or social post above to generate one.' : 'Drafts can be requested once the analysis is ready.'}
                </EmptyState>
              </Card>
            ) : null}
            {drafts.map((communication) => (
              <CommunicationCard key={communication.id} communication={communication} />
            ))}
          </section>
        </div>
        <div>
          <ActivityTimeline documentId={doc.id} />
        </div>
      </div>
    </div>
  )
}
