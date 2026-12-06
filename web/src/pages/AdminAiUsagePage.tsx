import { Activity } from 'lucide-react'
import { useState } from 'react'
import { errorMessage } from '../api/errors'
import { AI_USAGE_PERIODS, useAiUsage } from '../api/queries'
import type { AiUsage } from '../api/types'
import { Alert, Card, CardHeader, EmptyState, Field, Select, Skeleton } from '../components/ui'
import { formatDateTime, formatTokens, formatUsd, humanize } from '../lib/format'

/** Model calls, tokens, cost and failures from ai_invocations (ADMIN only, Phase 7). */
export function AdminAiUsagePage() {
  const [days, setDays] = useState<number>(7)
  const usage = useAiUsage(days)

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold text-slate-900">AI usage</h1>
          <p className="mt-1 text-sm text-slate-500">Every model call with its tokens, latency and cost.</p>
        </div>
        <div className="w-40">
          <Field label="Period" htmlFor="ai-usage-period">
            <Select id="ai-usage-period" value={days} onChange={(event) => setDays(Number(event.target.value))}>
              {AI_USAGE_PERIODS.map((period) => (
                <option key={period} value={period}>
                  {period === 1 ? 'Last 24 hours' : `Last ${period} days`}
                </option>
              ))}
            </Select>
          </Field>
        </div>
      </div>
      {usage.isPending ? (
        <Skeleton className="h-40 w-full" />
      ) : usage.isError ? (
        <Alert>{errorMessage(usage.error)}</Alert>
      ) : usage.data.totalCalls === 0 ? (
        <Card>
          <EmptyState icon={<Activity aria-hidden className="size-6" />} title="No model calls in this period" />
        </Card>
      ) : (
        <UsageDetails usage={usage.data} />
      )}
    </div>
  )
}

function UsageDetails({ usage }: { usage: AiUsage }) {
  const failureRate = usage.totalCalls ? Math.round((usage.failedCalls / usage.totalCalls) * 100) : 0
  return (
    <>
      <dl className="grid grid-cols-2 gap-4 sm:grid-cols-4">
        <Stat label="Model calls" value={usage.totalCalls.toLocaleString()} />
        <Stat label="Failed" value={`${usage.failedCalls} (${failureRate}%)`} />
        <Stat label="Tokens in / out" value={`${formatTokens(usage.tokensIn)} / ${formatTokens(usage.tokensOut)}`} />
        <Stat
          label="Cost"
          value={formatUsd(usage.totalCostUsd)}
          hint={usage.unpricedCalls > 0 ? `${usage.unpricedCalls} calls without a configured price` : undefined}
        />
      </dl>
      <Card>
        <CardHeader title="By operation and model" />
        <div className="overflow-x-auto">
          <table className="w-full text-left text-sm">
            <thead className="text-xs text-slate-500 uppercase">
              <tr>
                <th className="px-5 py-2 font-medium">Operation</th>
                <th className="px-5 py-2 font-medium">Model</th>
                <th className="px-5 py-2 text-right font-medium">Calls</th>
                <th className="px-5 py-2 text-right font-medium">Failed</th>
                <th className="px-5 py-2 text-right font-medium">Tokens in / out</th>
                <th className="px-5 py-2 text-right font-medium">Avg latency</th>
                <th className="px-5 py-2 text-right font-medium">Cost</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {usage.byOperation.map((row) => (
                <tr key={`${row.operation}-${row.model}`}>
                  <td className="px-5 py-2 text-slate-900">{humanize(row.operation)}</td>
                  <td className="px-5 py-2 text-slate-600">{row.model ?? 'unknown'}</td>
                  <td className="px-5 py-2 text-right tabular-nums">{row.calls}</td>
                  <td className="px-5 py-2 text-right tabular-nums">{row.failures}</td>
                  <td className="px-5 py-2 text-right tabular-nums">
                    {formatTokens(row.tokensIn)} / {formatTokens(row.tokensOut)}
                  </td>
                  <td className="px-5 py-2 text-right tabular-nums">{Math.round(row.avgLatencyMs)} ms</td>
                  <td className="px-5 py-2 text-right tabular-nums">{row.costUsd === null ? '—' : formatUsd(row.costUsd)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </Card>
      {usage.recentFailures.length > 0 ? (
        <Card>
          <CardHeader title="Recent failures" />
          <ul className="divide-y divide-slate-100">
            {usage.recentFailures.map((failure, index) => (
              <li key={index} className="space-y-1 px-5 py-3 text-sm">
                <p className="text-slate-900">
                  {humanize(failure.operation)} · {failure.model ?? 'unknown model'}
                  <span className="ml-2 text-xs text-slate-500">{formatDateTime(failure.at)}</span>
                </p>
                <p className="font-mono text-xs break-all text-red-700">{failure.error ?? 'No error message'}</p>
              </li>
            ))}
          </ul>
        </Card>
      ) : null}
    </>
  )
}

function Stat({ label, value, hint }: { label: string; value: string; hint?: string }) {
  return (
    <Card className="px-5 py-4">
      <dt className="text-xs font-medium text-slate-500 uppercase">{label}</dt>
      <dd className="mt-1 text-xl font-semibold text-slate-900 tabular-nums">{value}</dd>
      {hint ? <dd className="mt-1 text-xs text-amber-700">{hint}</dd> : null}
    </Card>
  )
}
