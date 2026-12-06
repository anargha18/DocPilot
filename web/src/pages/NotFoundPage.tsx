import { SearchX } from 'lucide-react'
import { Link } from 'react-router'
import { EmptyState } from '../components/ui'

export function NotFoundPage({ what = 'page' }: { what?: string }) {
  return (
    <EmptyState icon={<SearchX className="size-6" />} title={`This ${what} does not exist`}>
      It may have been removed, or it belongs to another account.{' '}
      <Link to="/documents" className="font-medium text-indigo-600 hover:text-indigo-500">
        Back to your documents
      </Link>
    </EmptyState>
  )
}
