import { Mail, Share2 } from 'lucide-react'
import { useState } from 'react'
import { errorMessage } from '../api/errors'
import { useRequestDraft } from '../api/queries'
import type { CommunicationType } from '../api/types'
import { cn } from '../lib/cn'
import { Alert, Button, Field, Select } from './ui'

const TONES = ['', 'Professional', 'Friendly', 'Formal', 'Enthusiastic', 'Concise']
const PLATFORMS = ['X', 'LinkedIn']

const TYPES: Array<{ type: CommunicationType; label: string; description: string; icon: typeof Mail }> = [
  { type: 'EMAIL', label: 'Email', description: 'Subject and body', icon: Mail },
  { type: 'SOCIAL', label: 'Social post', description: 'Up to 280 characters', icon: Share2 },
]

/** Asks the worker for a new draft (202); it appears as "Queued" and updates through the event stream. */
export function RequestDraftForm({ documentId }: { documentId: string }) {
  const request = useRequestDraft(documentId)
  const [type, setType] = useState<CommunicationType>('EMAIL')
  const [tone, setTone] = useState('')
  const [platform, setPlatform] = useState(PLATFORMS[0]!)

  const submit = () =>
    request.mutate({
      type,
      ...(tone ? { tone } : {}),
      ...(type === 'SOCIAL' ? { targetPlatform: platform } : {}),
    })

  return (
    <div className="space-y-4">
      <fieldset>
        <legend className="mb-2 text-sm font-medium text-slate-700">What should DocPilot write?</legend>
        <div className="grid gap-2 sm:grid-cols-2">
          {TYPES.map(({ type: option, label, description, icon: Icon }) => (
            <label
              key={option}
              className={cn(
                'flex cursor-pointer items-center gap-3 rounded-lg p-3 ring-1 transition-colors',
                type === option ? 'bg-indigo-50 ring-2 ring-indigo-500' : 'bg-white ring-slate-200 hover:bg-slate-50',
              )}
            >
              <input
                type="radio"
                name="communication-type"
                value={option}
                checked={type === option}
                onChange={() => setType(option)}
                className="sr-only"
              />
              <Icon aria-hidden className={cn('size-5', type === option ? 'text-indigo-600' : 'text-slate-400')} />
              <span>
                <span className="block text-sm font-medium text-slate-900">{label}</span>
                <span className="block text-xs text-slate-500">{description}</span>
              </span>
            </label>
          ))}
        </div>
      </fieldset>
      <div className="grid gap-4 sm:grid-cols-2">
        <Field label="Tone" htmlFor="tone">
          <Select id="tone" value={tone} onChange={(event) => setTone(event.target.value)}>
            {TONES.map((option) => (
              <option key={option} value={option}>
                {option || 'Match the document'}
              </option>
            ))}
          </Select>
        </Field>
        {type === 'SOCIAL' ? (
          <Field label="Platform" htmlFor="platform">
            <Select id="platform" value={platform} onChange={(event) => setPlatform(event.target.value)}>
              {PLATFORMS.map((option) => (
                <option key={option}>{option}</option>
              ))}
            </Select>
          </Field>
        ) : null}
      </div>
      {request.isError ? <Alert>{errorMessage(request.error)}</Alert> : null}
      <Button onClick={submit} loading={request.isPending}>
        Generate draft
      </Button>
    </div>
  )
}
