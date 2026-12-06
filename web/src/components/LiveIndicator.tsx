import type { StreamState } from '../api/sse'
import { cn } from '../lib/cn'

const labels: Record<StreamState, string> = {
  connecting: 'Connecting…',
  live: 'Live',
  reconnecting: 'Reconnecting…',
  closed: 'Offline',
}

/** Shows whether status changes arrive in real time (Server-Sent Events). */
export function LiveIndicator({ state }: { state: StreamState }) {
  return (
    <span className="inline-flex items-center gap-1.5 text-xs text-slate-500" title="Live status updates">
      <span
        aria-hidden
        className={cn(
          'size-2 rounded-full',
          state === 'live' ? 'bg-emerald-500' : state === 'closed' ? 'bg-slate-300' : 'animate-pulse bg-amber-400',
        )}
      />
      {labels[state]}
    </span>
  )
}
