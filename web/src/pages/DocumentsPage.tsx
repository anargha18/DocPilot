import { ChevronLeft, ChevronRight, FileText } from 'lucide-react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { errorMessage } from '../api/errors'
import { PAGE_SIZE, useDocuments } from '../api/queries'
import { DocumentStatusBadge } from '../components/StatusBadge'
import { UploadDropzone } from '../components/UploadDropzone'
import { Alert, Button, Card, CardHeader, EmptyState, Skeleton } from '../components/ui'
import { formatBytes, formatRelative } from '../lib/format'

export function DocumentsPage() {
  const navigate = useNavigate()
  const [params, setParams] = useSearchParams()
  const page = Math.max(0, Number(params.get('page') ?? 0) || 0)
  const documents = useDocuments(page)
  const data = documents.data

  const goTo = (next: number) => setParams(next > 0 ? { page: String(next) } : {})

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold text-slate-900">Documents</h1>
        <p className="mt-1 text-sm text-slate-500">
          Upload a document; DocPilot analyses it, then drafts emails and social posts for you to review.
        </p>
      </div>

      <UploadDropzone onUploaded={(document) => navigate(`/documents/${document.id}`)} />

      <Card>
        <CardHeader
          title="Your documents"
          description={data ? `${data.totalElements} ${data.totalElements === 1 ? 'document' : 'documents'}` : undefined}
        />
        {documents.isPending ? (
          <div className="space-y-3 p-5">
            {[0, 1, 2].map((row) => (
              <Skeleton key={row} className="h-10" />
            ))}
          </div>
        ) : documents.isError ? (
          <div className="p-5">
            <Alert>{errorMessage(documents.error)}</Alert>
          </div>
        ) : data && data.items.length === 0 ? (
          <EmptyState icon={<FileText className="size-6" />} title="No documents yet">
            Upload your first document above.
          </EmptyState>
        ) : (
          <ul className="divide-y divide-slate-100">
            {data?.items.map((document) => (
              <li key={document.id}>
                <Link
                  to={`/documents/${document.id}`}
                  className="flex items-center gap-4 px-5 py-3.5 transition-colors hover:bg-slate-50"
                >
                  <FileText aria-hidden className="size-5 shrink-0 text-slate-400" />
                  <div className="min-w-0 flex-1">
                    <p className="truncate text-sm font-medium text-slate-900">{document.filename}</p>
                    <p className="text-xs text-slate-500">
                      {formatBytes(document.fileSize)} · uploaded {formatRelative(document.createdAt)}
                    </p>
                  </div>
                  <DocumentStatusBadge status={document.status} />
                </Link>
              </li>
            ))}
          </ul>
        )}
        {data && data.totalPages > 1 ? (
          <div className="flex items-center justify-between border-t border-slate-100 px-5 py-3">
            <p className="text-xs text-slate-500">
              Page {data.page + 1} of {data.totalPages} · {PAGE_SIZE} per page
            </p>
            <div className="flex gap-2">
              <Button variant="secondary" size="sm" disabled={page === 0} onClick={() => goTo(page - 1)} icon={<ChevronLeft aria-hidden className="size-4" />}>
                Previous
              </Button>
              <Button variant="secondary" size="sm" disabled={page + 1 >= data.totalPages} onClick={() => goTo(page + 1)}>
                Next
                <ChevronRight aria-hidden className="size-4" />
              </Button>
            </div>
          </div>
        ) : null}
      </Card>
    </div>
  )
}
