import api from './versioned-client'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest } from './oidc-transport'

export interface CatalogProduct {
  productCode: string
  purchaseMode: string
  lineType: string
  displayName: string
  featureBundleCode?: string | null
  quotaProfileCode?: string | null
  planKey?: string | null
  tierKey?: string | null
  bundleKey?: string | null
  seatFeatureKey?: string | null
  priceMinor: number
  currencyCode: string
  creditAmountMinor?: number | null
  includedSeats?: number | null
}

export interface CheckoutSession {
  checkoutSessionId: string
  redirectUrl: string
  providerHint: string
}

export interface CommerceCart {
  cartId: string
  tenantId: string
  userId?: string
  lines: Array<{ productCode: string; quantity: number }>
  createdAt: string
  updatedAt: string
}

export const CommerceAPI = {
  async listProducts(tenantId: string, market = 'GLOBAL', signal?: AbortSignal): Promise<CatalogProduct[]> {
    if (!tenantId?.trim() || tenantId === 'GLOBAL' || !market.trim()) throw new Error('Select a catalog scope')
    return sessionBoundRequest(config =>
      versionlessApi.get('/commerce/products', { ...config, params: { tenantId, market } }), signal)
  },

  async createCheckoutSession(payload: {
    tenantId: string
    productCode: string
    userId?: string
    successUrl?: string
    cancelUrl?: string
  }): Promise<CheckoutSession> {
    const { data } = await api.post('/commerce/checkout-sessions', payload)
    return data
  },

  async confirmCheckout(sessionId: string, userId?: string): Promise<unknown> {
    const { data } = await api.post(`/commerce/checkout-sessions/${sessionId}/confirm`, { userId })
    return data
  },

  async createCart(tenantId: string, userId?: string): Promise<CommerceCart> {
    const { data } = await api.post('/commerce/carts', { tenantId, userId })
    return data
  },

  async addCartLine(cartId: string, productCode: string, quantity = 1): Promise<CommerceCart> {
    const { data } = await api.post(`/commerce/carts/${cartId}/lines`, { productCode, quantity })
    return data
  },

  async checkoutCart(cartId: string, successUrl?: string, cancelUrl?: string): Promise<CheckoutSession> {
    const { data } = await api.post(`/commerce/carts/${cartId}/checkout-sessions`, { successUrl, cancelUrl })
    return data
  },
}
