import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { HashRouter } from 'react-router-dom';
import { CssBaseline, ThemeProvider, createTheme } from '@mui/material';
import { App } from './App.tsx';

const theme = createTheme({
  palette: {
    primary: { main: '#2563a6' },
    secondary: { main: '#008575' },
    background: { default: '#f5f7fa' },
    text: { primary: '#172c40', secondary: '#526579' },
  },
  typography: {
    fontFamily: 'Inter, system-ui, sans-serif',
    h3: { fontSize: 'clamp(1.7rem, 3vw, 2.25rem)', fontWeight: 650, letterSpacing: '-.03em' },
    h4: { fontSize: '1.8rem', fontWeight: 600 },
    h5: { fontSize: '1.35rem', fontWeight: 600 },
    h6: { fontSize: '1.05rem', fontWeight: 600 },
  },
  shape: { borderRadius: 12 },
  components: {
    MuiButton: { styleOverrides: { root: { textTransform: 'none', fontWeight: 600 } } },
    MuiToggleButton: { styleOverrides: { root: { textTransform: 'none' } } },
    MuiTableCell: {
      styleOverrides: { head: { fontWeight: 600, background: '#f0f4f8', whiteSpace: 'nowrap' } },
    },
  },
});
createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <ThemeProvider theme={theme}>
      <CssBaseline />
      <HashRouter>
        <App />
      </HashRouter>
    </ThemeProvider>
  </StrictMode>,
);
