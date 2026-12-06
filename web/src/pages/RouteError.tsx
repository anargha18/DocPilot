import { Link, useRouteError } from 'react-router'
import { Alert } from '../components/ui'

/** Last resort when rendering a route throws. Details go to the console, not the page. */
export function RouteError() {
  const error = useRouteError()
  console.error(error)
  return (
    <div className="mx-auto max-w-md px-4 py-16">
      <Alert>
        Something went wrong while showing this page.{' '}
        <Link to="/documents" className="font-medium underline">
          Back to your documents
        </Link>
      </Alert>
    </div>
  )
}
