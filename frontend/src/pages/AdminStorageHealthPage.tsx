import { Link } from '@tanstack/react-router'

export default function AdminStorageHealthPage() {
  return (
    <div className="min-h-screen bg-gray-950 text-gray-100">
      {/* Header */}
      <div className="border-b border-gray-800 px-6 py-4">
        <div className="flex items-center justify-between">
          <div>
            <h1 className="text-xl font-bold">Storage Health</h1>
            <p className="text-sm text-gray-400">Inspect StorageRuntime reference consistency</p>
          </div>
          <div className="flex gap-2">
            <span className="rounded bg-blue-900 px-2 py-1 text-xs text-blue-200">Admin Console</span>
            <span className="rounded bg-green-900 px-2 py-1 text-xs text-green-200">Report-only</span>
          </div>
        </div>
      </div>

      <div className="p-6">
        {/* Report-only Guarantee Banner */}
        <div className="mb-6 rounded-lg border border-green-800 bg-green-950 p-4">
          <div className="flex items-center gap-2">
            <span className="text-green-400">🔒</span>
            <div>
              <div className="font-semibold text-green-200">Report-only Guarantee</div>
              <div className="text-sm text-green-300">
                This page never deletes or mutates Product, Artifact, StorageReference, RAW_MEDIA, files, or remote objects.
              </div>
            </div>
          </div>
        </div>

        <p role="status" className="mb-6 rounded-lg border border-gray-800 bg-gray-900 p-4">
          Storage health is unavailable. This console has no project-scoped report. No consistency check has run.
        </p>
        {/* Links */}
        <div className="mt-4 flex gap-4 text-sm">
          <Link to="/admin/render-jobs" className="text-blue-400 hover:underline">Admin Render Jobs</Link>
          <Link to="/operations/renders" className="text-blue-400 hover:underline">Dev Console</Link>
        </div>
      </div>
    </div>
  )
}
