import { Sparkles } from 'lucide-react'
import { errorMessage } from '../api/errors'
import { useAnalysis } from '../api/queries'
import { Alert, Card, CardHeader, Skeleton } from './ui'

export function AnalysisPanel({ documentId }: { documentId: string }) {
  const analysis = useAnalysis(documentId, true)

  return (
    <Card>
      <CardHeader
        title={
          <span className="inline-flex items-center gap-2">
            <Sparkles aria-hidden className="size-4 text-indigo-500" />
            Analysis
          </span>
        }
        actions={
          analysis.data?.category ? (
            <span className="rounded-full bg-slate-100 px-2.5 py-0.5 text-xs font-medium text-slate-700">
              {analysis.data.category}
            </span>
          ) : null
        }
      />
      <div className="space-y-4 px-5 py-4">
        {analysis.isPending ? (
          <>
            <Skeleton className="h-4 w-full" />
            <Skeleton className="h-4 w-5/6" />
            <Skeleton className="h-4 w-2/3" />
          </>
        ) : analysis.isError ? (
          <Alert>{errorMessage(analysis.error)}</Alert>
        ) : (
          <>
            <p className="text-sm leading-relaxed text-slate-700">{analysis.data.summary}</p>
            {analysis.data.keyFacts.length > 0 ? (
              <div>
                <h3 className="mb-2 text-xs font-semibold tracking-wide text-slate-500 uppercase">Key facts</h3>
                <ul className="list-disc space-y-1 pl-5 text-sm text-slate-700 marker:text-slate-400">
                  {analysis.data.keyFacts.map((fact, index) => (
                    <li key={index}>{fact}</li>
                  ))}
                </ul>
              </div>
            ) : null}
          </>
        )}
      </div>
    </Card>
  )
}
