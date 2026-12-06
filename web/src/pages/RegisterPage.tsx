import { zodResolver } from '@hookform/resolvers/zod'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useNavigate } from 'react-router'
import { z } from 'zod'
import { ApiError, errorMessage } from '../api/errors'
import { register as registerAccount } from '../api/session'
import { Alert, Button, Field, Input } from '../components/ui'
import { AuthCard } from './AuthCard'

const MIN_PASSWORD = 12
const MAX_PASSWORD_BYTES = 72

// Mirrors the API's PasswordPolicy (ADR-0009); the server stays the authority
const schema = z
  .object({
    email: z.email('Enter a valid email address').max(320),
    displayName: z.string().trim().max(100, 'At most 100 characters'),
    password: z
      .string()
      .min(MIN_PASSWORD, `At least ${MIN_PASSWORD} characters`)
      .refine((value) => new TextEncoder().encode(value).length <= MAX_PASSWORD_BYTES, 'Too long (at most 72 bytes)'),
    confirmPassword: z.string(),
  })
  .refine((form) => form.password === form.confirmPassword, {
    path: ['confirmPassword'],
    message: 'Passwords do not match',
  })

type RegisterForm = z.infer<typeof schema>

export function RegisterPage() {
  const navigate = useNavigate()
  const [serverError, setServerError] = useState<string | null>(null)
  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<RegisterForm>({
    resolver: zodResolver(schema),
    defaultValues: { email: '', displayName: '', password: '', confirmPassword: '' },
  })

  const onSubmit = async ({ email, password, displayName }: RegisterForm) => {
    setServerError(null)
    try {
      const user = await registerAccount(email, password, displayName || null)
      navigate('/login', { replace: true, state: { registered: user.email } })
    } catch (error) {
      if (error instanceof ApiError && error.status === 409) {
        setServerError('An account with this email already exists.')
      } else if (error instanceof ApiError && error.status === 403) {
        setServerError('Registration is closed. Ask an administrator for an account.')
      } else {
        setServerError(errorMessage(error))
      }
    }
  }

  return (
    <AuthCard
      title="Create your account"
      subtitle="Your documents are visible only to you"
      footer={
        <>
          Already have an account?{' '}
          <Link to="/login" className="font-medium text-indigo-600 hover:text-indigo-500">
            Sign in
          </Link>
        </>
      }
    >
      <form noValidate onSubmit={handleSubmit(onSubmit)} className="space-y-4">
        {serverError ? <Alert>{serverError}</Alert> : null}
        <Field label="Email" htmlFor="email" error={errors.email?.message}>
          <Input id="email" type="email" autoComplete="email" autoFocus aria-invalid={errors.email ? true : undefined} aria-describedby="email-message" {...register('email')} />
        </Field>
        <Field label="Name (optional)" htmlFor="displayName" error={errors.displayName?.message}>
          <Input id="displayName" autoComplete="name" aria-describedby="displayName-message" {...register('displayName')} />
        </Field>
        <Field label="Password" htmlFor="password" error={errors.password?.message} hint={`At least ${MIN_PASSWORD} characters`}>
          <Input id="password" type="password" autoComplete="new-password" aria-invalid={errors.password ? true : undefined} aria-describedby="password-message" {...register('password')} />
        </Field>
        <Field label="Confirm password" htmlFor="confirmPassword" error={errors.confirmPassword?.message}>
          <Input id="confirmPassword" type="password" autoComplete="new-password" aria-invalid={errors.confirmPassword ? true : undefined} aria-describedby="confirmPassword-message" {...register('confirmPassword')} />
        </Field>
        <Button type="submit" className="w-full" loading={isSubmitting}>
          Create account
        </Button>
      </form>
    </AuthCard>
  )
}
