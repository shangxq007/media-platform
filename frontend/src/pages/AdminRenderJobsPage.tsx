import { Link } from '@tanstack/react-router'

export default function AdminRenderJobsPage() {
  return (
    <div className="min-h-screen bg-gray-950 text-gray-100">
      {/* Header */}
      <div className="border-b border-gray-800 px-6 py-4">
        <div className="flex items-center justify-between">
          <div>
            <h1 className="text-xl font-bold">Render Jobs</h1>
            <p className="text-sm text-gray-400">Render activity and diagnostics</p>
          </div>
          <span className="rounded bg-blue-900 px-2 py-1 text-xs text-blue-200">Admin Console</span>
        </div>
      </div>

      <div className="p-6">
        <p role="status" className="mb-6 rounded-lg border border-gray-800 bg-gray-900 p-4">
          Project metrics are unavailable in this console. No job counts have been loaded.
        </p>
        {/* Info */}
        <div className="rounded-lg border border-gray-800 bg-gray-900 p-4">
          <h2 className="mb-2 font-semibold">RenderJob List</h2>
          <p className="text-sm text-gray-400">
            Use the operations view to inspect render activity.
          </p>
          <p className="mt-2 text-sm text-gray-400">
            For detailed per-job lifecycle events, visit{' '}
            <Link to="/operations/renders" className="text-blue-400 hover:underline">
              /operations/renders
            </Link>
          </p>
        </div>
      </div>
    </div>
  )
}
