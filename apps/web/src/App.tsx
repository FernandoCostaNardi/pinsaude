import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom'
import { AuthProvider, useAuth } from './auth/AuthContext'
import { ProtectedRoute }    from './components/ProtectedRoute'
import { Shell }             from './layouts/Shell'
import { LoginPage }         from './pages/LoginPage'
import { CadastroMedicoWizardPage } from './pages/CadastroMedicoWizardPage'
import { Dashboard }         from './pages/Dashboard'
import { UsuariosShellPage } from './pages/UsuariosShellPage'
import { EmpresasPage }      from './pages/EmpresasPage'
import { TomadoresPage }     from './pages/TomadoresPage'
import { MedicosPage }              from './pages/MedicosPage'
import { MedicoPerfilPage }         from './pages/MedicoPerfilPage'
import { AprovacaoOnboardingPage }  from './pages/AprovacaoOnboardingPage'
import { ProducoesPage }    from './pages/ProducoesPage'
import { ProducaoNovaPage } from './pages/ProducaoNovaPage'
import { ConfiguracaoFiscalPage }   from './pages/ConfiguracaoFiscalPage'
import { NotasPage }               from './pages/NotasPage'
import { NfseEmissaoPage }         from './pages/NfseEmissaoPage'
import { LotePage }                from './pages/LotePage'
import { UnderConstruction }        from './pages/UnderConstruction'
import { MinhasNotasPage }           from './pages/MinhasNotasPage'
import { ExtratoPage }               from './pages/ExtratoPage'
import { PortalProducaoNovaPage }    from './pages/PortalProducaoNovaPage'
import { ConciliacaoUploadPage }      from './pages/ConciliacaoUploadPage'
import { ConciliacaoAssistidaPage }  from './pages/ConciliacaoAssistidaPage'
import { PosicaoCaixaPage }          from './pages/PosicaoCaixaPage'
import { LedgerExtratoPage }         from './pages/LedgerExtratoPage'
import { FrequenciasPage }           from './pages/FrequenciasPage'
import { PortalFrequenciaPage }      from './pages/PortalFrequenciaPage'
import { FechamentoPage }            from './pages/FechamentoPage'
import { WhatsappPage }              from './pages/WhatsappPage'

/** Médico não tem dashboard: a tela inicial do portal é o Extrato. */
function HomePage() {
  const { user } = useAuth()
  const roles = user?.realm_access?.roles ?? []
  if (roles.includes('medico')) return <Navigate replace to="/portal/extrato" />
  return <Dashboard />
}

export default function App() {
  return (
    <BrowserRouter>
      <AuthProvider>
        <Routes>
          <Route path="/login" element={<LoginPage />} />
          <Route path="/cadastro-medico" element={<CadastroMedicoWizardPage />} />
          <Route
            element={
              <ProtectedRoute>
                <Shell />
              </ProtectedRoute>
            }
          >
            <Route path="/"            element={<HomePage />} />
            <Route path="/usuarios"    element={<UsuariosShellPage />} />
            <Route path="/medicos"             element={<MedicosPage />} />
            <Route path="/medicos/aprovacao"  element={<AprovacaoOnboardingPage />} />
            <Route path="/medicos/:id"        element={<MedicoPerfilPage />} />
            <Route path="/empresas"    element={<EmpresasPage />} />
            <Route path="/tomadores"   element={<TomadoresPage />} />
            <Route path="/producao"          element={<ProducoesPage />} />
            <Route path="/producao/nova"     element={<ProducaoNovaPage />} />
            <Route path="/parametros-fiscais" element={<Navigate replace to="/fiscal/config" />} />
            <Route path="/fiscal/config"      element={<ConfiguracaoFiscalPage />} />
            <Route path="/notas"                      element={<NotasPage />} />
            <Route path="/notas/emitir/:producaoId"   element={<NfseEmissaoPage />} />
            <Route path="/notas/lote"                 element={<LotePage />} />
            <Route path="/portal/dashboard" element={<Navigate replace to="/portal/extrato" />} />
            <Route path="/portal/notas"     element={<MinhasNotasPage />} />
            <Route path="/portal/extrato"        element={<ExtratoPage />} />
            <Route path="/portal/producao/nova"  element={<PortalProducaoNovaPage />} />
            <Route path="/portal/frequencias"    element={<PortalFrequenciaPage />} />
            <Route path="/frequencias"           element={<FrequenciasPage />} />
            <Route path="/fechamentos"           element={<FechamentoPage />} />
            <Route path="/repasses"           element={<UnderConstruction title="Repasses" epic="EPIC-09" />} />
            <Route path="/conciliacao"           element={<ConciliacaoAssistidaPage />} />
            <Route path="/conciliacao/assistida" element={<ConciliacaoAssistidaPage />} />
            <Route path="/conciliacao/upload"    element={<ConciliacaoUploadPage />} />
            <Route path="/conciliacao/caixa"     element={<PosicaoCaixaPage />} />
            <Route path="/financeiro/ledger"     element={<LedgerExtratoPage />} />
            <Route path="/whatsapp"    element={<WhatsappPage />} />
            <Route path="/gestao"      element={<UnderConstruction title="Gestão"      epic="EPIC-10" />} />
          </Route>
        </Routes>
      </AuthProvider>
    </BrowserRouter>
  )
}
