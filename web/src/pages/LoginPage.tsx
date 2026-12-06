import { zodResolver } from '@hookform/resolvers/zod'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useLocation } from 'react-router'
import { z } from 'zod'
import { ApiError, errorMessage } from '../api/errors'
import { useAuth } from '../auth/context'
import { Alert, Button, Field, Input } from '../components/ui'
import { AuthCard } from './AuthCard'

const schema = z.object({
  email: z.email('Enter a valid email address'),
  password: z.string().min(1, 'Enter your password'),
})

type LoginForm = z.infer<typeof schema>

export function LoginPage() {
  const { login, restoreError } = useAuth()
  const location = useLocation()
  const registered = (location.state as { registered?: string } | null)?.registered
  const [serverError, setServerError] = useState<string | null>(null)
  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<LoginForm>({ resolver: zodResolver(schema), defaultValues: { email: registered ?? '', password: '' } })

  const onSubmit = async ({ email, password }: LoginForm) => {
    setServerError(null)
    try {
      // AnonymousOnly redirects once the session is set
      await login(email, password)
    } catch (error) {
      setServerError(
        error instanceof ApiError && error.status === 401 ? 'Incorrect email or password.' : errorMessage(error),
      )
    }
  }

  return (
    <AuthCard
      title="Sign in to DocPilot"
      subtitle="Turn documents into reviewed emails and posts"
      footer={
        <>
          No account yet?{' '}
          <Link to="/register" className="font-medium text-indigo-600 hover:text-indigo-500">
            Create one
          </Link>
        </>
      }
    >
      <form noValidate onSubmit={handleSubmit(onSubmit)} className="space-y-4">
        {registered ? <Alert tone="success">Account created. You can sign in now.</Alert> : null}
        {restoreError ? <Alert tone="info">Could not reach the server to restore your session.</Alert> : null}
        {serverError ? <Alert>{serverError}</Alert> : null}
        <Field label="Email" htmlFor="email" error={errors.email?.message}>
          <Input
            id="email"
            type="email"
            autoComplete="username"
            autoFocus={!registered}
            aria-invalid={errors.email ? true : undefined}
            aria-describedby="email-message"
            {...register('email')}
          />
        </Field>
        <Field label="Password" htmlFor="password" error={errors.password?.message}>
          <Input
            id="password"
            type="password"
            autoComplete="current-password"
            autoFocus={Boolean(registered)}
            aria-invalid={errors.password ? true : undefined}
            aria-describedby="password-message"
            {...register('password')}
          />
        </Field>
        <Button type="submit" className="w-full" loading={isSubmitting}>
          Sign in
        </Button>
      </form>
    </AuthCard>
  )
}
