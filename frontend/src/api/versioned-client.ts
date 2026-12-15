import axios from 'axios'
import type { ErrorResponse } from '@/types'
import { getErrorMessage } from '@/utils/i18n'
import { isOidcEnabled } from '@/auth/oidcConfig'
import { bindOidcRequest, handleOidcResponseError } from './oidc-transport'
import { DEV_AUTH_TOKEN_PROXY_PATH } from './dev/dev-auth'

const api = axios.create({
  baseURL: '/api/v1',
  headers: { 'Content-Type': 'application/json' }
})

let devAuthBootstrap: Promise<void> | null = null

/** Attach dev JWT when backend runs with app.security.enabled=true and profile dev. */
export async function bootstrapDevAuth(): Promise<void> {
  if (isOidcEnabled()) return
  if (!devAuthBootstrap) {
    devAuthBootstrap = (async () => {
      const cached = localStorage.getItem('dev_access_token')
      if (cached) {
        api.defaults.headers.common.Authorization = `Bearer ${cached}`
        return
      }
      try {
        // Dev-only: go through the vite dev-server proxy, which injects X-Dev-Auth-Secret.
        // The browser never sees the secret (see src/api/dev/dev-auth.ts and vite.config.ts).
        const { data } = await axios.post(DEV_AUTH_TOKEN_PROXY_PATH, { userId: 'user-1' })
        if (data?.accessToken) {
          localStorage.setItem('dev_access_token', data.accessToken)
          api.defaults.headers.common.Authorization = `Bearer ${data.accessToken}`
        }
      } catch {
        /* security disabled or dev endpoint unavailable */
      }
    })()
  }
  await devAuthBootstrap
}

api.interceptors.request.use(async config => {
  if (isOidcEnabled()) {
    await bindOidcRequest(config)
  } else if (import.meta.env.DEV) {
    await bootstrapDevAuth()
    // Axios materializes request headers before interceptors run. Bind the
    // token to this in-flight config as well as the defaults used by later
    // requests, so a direct product deep link cannot race dev bootstrap.
    const token = localStorage.getItem('dev_access_token')
    if (token && !config.headers.Authorization) {
      config.headers.Authorization = `Bearer ${token}`
    }
  }
  return config
})

api.interceptors.response.use(
  resp => resp,
  async err => {
    const errorData = err.response?.data as ErrorResponse | undefined
    if (errorData?.errorCode) {
      errorData.message = getErrorMessage(errorData.errorCode)
    }
    await handleOidcResponseError(err)
    console.error('API error:', err.response?.status, errorData || err.message)
    return Promise.reject(err)
  }
)

export default api
