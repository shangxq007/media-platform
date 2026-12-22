import { LocalizationProvider } from './localization'
import { getOidcSettings, isOidcEnabled } from './auth/oidcConfig'
import { getOidcUser, handleOAuthCallback, signInRedirect } from './auth/oidcClient'
import { returnPath } from './auth/returnPath'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { RouterProvider, createRouter } from '@tanstack/react-router'
import { routeTree } from './app/routeTree'
import './styles/index.css'

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 1000 * 60 * 5,
      retry: 1,
    },
  },
})

const router = createRouter({
  routeTree,
  context: { queryClient },
  defaultPreload: 'intent',
})

declare module '@tanstack/react-router' {
  interface Register {
    router: typeof router
  }
}

async function start() {
  if (isOidcEnabled()) {
    const callback = new URL(getOidcSettings().redirectUri, location.origin)
    const query = new URLSearchParams(location.search)
    if (location.origin === callback.origin && location.pathname === callback.pathname
        && query.has('state') && (query.has('code') || query.has('error'))) {
      await handleOAuthCallback()
      const target = returnPath(sessionStorage.getItem('oidc_post_login_redirect'), location.origin)
      sessionStorage.removeItem('oidc_post_login_redirect')
      location.replace(target)
      return
    }
    if (location.pathname.startsWith('/w/')) {
      const user = await getOidcUser()
      if (!user?.access_token || user.expired) {
        sessionStorage.setItem('oidc_post_login_redirect', location.pathname + location.search + location.hash)
        await signInRedirect()
        return
      }
    }
  }
  createRoot(document.getElementById('root')!).render(
    <StrictMode>
      <QueryClientProvider client={queryClient}>
        <LocalizationProvider><RouterProvider router={router} /></LocalizationProvider>
      </QueryClientProvider>
    </StrictMode>
  )
}

void start().catch(() => {
  document.getElementById('root')!.textContent = 'Sign-in could not be completed. Open your project to try again.'
})
