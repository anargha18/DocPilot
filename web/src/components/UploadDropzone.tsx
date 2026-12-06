import { FileUp } from 'lucide-react'
import { useId, useRef, useState, type DragEvent } from 'react'
import { ApiError, errorMessage } from '../api/errors'
import { useUploadDocument } from '../api/queries'
import type { DocumentResponse } from '../api/types'
import { cn } from '../lib/cn'
import { Alert, Spinner } from './ui'

export const MAX_UPLOAD_BYTES = 10 * 1024 * 1024
const ACCEPTED_EXTENSIONS = ['.pdf', '.docx', '.txt']

/** Quick checks before uploading; the API detects the real type from the content (ADR-0009). */
export function checkFile(file: File): string | null {
  const name = file.name.toLowerCase()
  if (!ACCEPTED_EXTENSIONS.some((extension) => name.endsWith(extension))) {
    return `${file.name}: only PDF, DOCX and TXT files are supported.`
  }
  if (file.size === 0) {
    return `${file.name} is empty.`
  }
  if (file.size > MAX_UPLOAD_BYTES) {
    return `${file.name} is larger than 10 MB.`
  }
  return null
}

function uploadError(error: unknown): string {
  if (error instanceof ApiError && error.status === 415) {
    return 'This file is not a real PDF, DOCX or text document.'
  }
  if (error instanceof ApiError && error.status === 413) {
    return 'The file is larger than 10 MB.'
  }
  if (error instanceof ApiError && error.status === 503) {
    return 'Storage is unavailable right now; nothing was saved. Please try again later.'
  }
  return errorMessage(error)
}

export function UploadDropzone({ onUploaded }: { onUploaded?: (document: DocumentResponse) => void }) {
  const inputId = useId()
  const input = useRef<HTMLInputElement>(null)
  const upload = useUploadDocument()
  const [dragging, setDragging] = useState(false)
  const [problem, setProblem] = useState<string | null>(null)

  const start = (file: File | undefined) => {
    if (!file) return
    const invalid = checkFile(file)
    setProblem(invalid)
    if (invalid) return
    upload.mutate(file, {
      onSuccess: (document) => onUploaded?.(document),
      onError: (error) => setProblem(uploadError(error)),
    })
  }

  const onDrop = (event: DragEvent<HTMLLabelElement>) => {
    event.preventDefault()
    setDragging(false)
    start(event.dataTransfer.files[0])
  }

  return (
    <div className="space-y-3">
      <label
        htmlFor={inputId}
        onDragOver={(event) => {
          event.preventDefault()
          setDragging(true)
        }}
        onDragLeave={() => setDragging(false)}
        onDrop={onDrop}
        className={cn(
          'flex cursor-pointer flex-col items-center justify-center rounded-xl border-2 border-dashed px-6 py-8 text-center transition-colors',
          dragging ? 'border-indigo-400 bg-indigo-50' : 'border-slate-300 bg-white hover:border-slate-400',
          upload.isPending && 'pointer-events-none opacity-70',
        )}
      >
        {upload.isPending ? (
          <Spinner label="Uploading…" />
        ) : (
          <>
            <FileUp aria-hidden className="mb-2 size-8 text-slate-400" />
            <span className="text-sm font-medium text-slate-900">
              Drop a document here or <span className="text-indigo-600">browse</span>
            </span>
            <span className="mt-1 text-xs text-slate-500">PDF, DOCX or TXT · up to 10 MB</span>
          </>
        )}
        <input
          ref={input}
          id={inputId}
          type="file"
          accept=".pdf,.docx,.txt,application/pdf,text/plain,application/vnd.openxmlformats-officedocument.wordprocessingml.document"
          className="sr-only"
          aria-label="Upload a document"
          disabled={upload.isPending}
          onChange={(event) => {
            start(event.target.files?.[0])
            event.target.value = ''
          }}
        />
      </label>
      {problem ? <Alert>{problem}</Alert> : null}
    </div>
  )
}
