import { screen } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { setSession } from '../api/session'
import { analysis, DOCUMENT_ID, session } from '../test/fixtures'
import { renderWithQuery } from '../test/render'
import { server } from '../test/server'
import { AnalysisPanel } from './AnalysisPanel'

function renderPanel() {
  setSession(session())
  return renderWithQuery(<AnalysisPanel documentId={DOCUMENT_ID} />)
}

describe('AnalysisPanel', () => {
  it('shows how the analysis was produced', async () => {
    server.use(
      http.get(`/api/v1/documents/${DOCUMENT_ID}/analysis`, () =>
        HttpResponse.json(
          analysis({
            provenance: {
              model: 'gpt-test',
              promptVersion: 'analysis-section.v1@3f36e0367637+analysis-merge.v1@ad2097355f3f',
              strategy: 'MAP_REDUCE',
              sectionCount: 6,
              tokensIn: 41000,
              tokensOut: 2400,
              latencyMs: 9000,
              costUsd: 0.0123,
            },
          }),
        ),
      ),
    )
    renderPanel()
    const footer = await screen.findByText(/gpt-test/)
    expect(footer).toHaveTextContent('prompt analysis-section v1, analysis-merge v1')
    expect(footer).toHaveTextContent('long document: 6 sections analysed separately')
    expect(footer).toHaveTextContent('43k tokens')
    expect(footer).toHaveTextContent('$0.01')
  })

  it('shows analyses from before provenance was recorded without a footer', async () => {
    server.use(
      http.get(`/api/v1/documents/${DOCUMENT_ID}/analysis`, () => HttpResponse.json(analysis({ provenance: null }))),
    )
    renderPanel()
    expect(await screen.findByText(/DocPilot 1.0 launches/)).toBeInTheDocument()
    expect(screen.queryByText(/tokens/)).not.toBeInTheDocument()
  })
})
